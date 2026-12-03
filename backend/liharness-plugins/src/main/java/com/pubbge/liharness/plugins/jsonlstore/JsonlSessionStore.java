package com.pubbge.liharness.plugins.jsonlstore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.SessionInfo;
import com.pubbge.liharness.session.SessionStore;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 每个会话一个 {@code <id>.jsonl} 文件：第一行是 {@link SessionInfo}，之后每行一条 {@link SessionEntry}。
 *
 * <p>只追加写入，进程崩溃最多丢失最后一行；读取时跳过无法解析的行（例如写了一半的行、新版本才有的事件类型）。
 * 会话元信息在首次访问时扫描目录加载，之后缓存在内存中。线程安全。
 */
final class JsonlSessionStore implements SessionStore {

    private static final System.Logger LOG = System.getLogger(JsonlSessionStore.class.getName());
    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .disable(SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();
    private static final Map<String, Class<?>> EVENT_TYPES = Arrays.stream(SessionEvent.class.getPermittedSubclasses())
        .collect(Collectors.toMap(Class::getSimpleName, Function.identity()));

    private final Path directory;
    private Map<String, SessionInfo> infos;

    JsonlSessionStore(Path directory) {
        this.directory = directory;
    }

    @Override
    public synchronized void create(SessionInfo info) {
        infos().put(info.id(), info);
        write(file(info.id()), MAPPER.valueToTree(info), StandardOpenOption.CREATE_NEW);
    }

    @Override
    public synchronized void append(SessionEntry entry) {
        if (!infos().containsKey(entry.sessionId())) {
            throw new IllegalArgumentException("会话 " + entry.sessionId() + " 不存在");
        }
        ObjectNode line = MAPPER.createObjectNode();
        line.put("sequence", entry.sequence());
        line.put("at", entry.at().toString());
        line.put("agent", entry.agent());
        line.put("type", entry.event().getClass().getSimpleName());
        line.set("event", MAPPER.valueToTree(entry.event()));
        write(file(entry.sessionId()), line, StandardOpenOption.APPEND);
    }

    @Override
    public synchronized List<SessionInfo> list() {
        return List.copyOf(infos().values());
    }

    @Override
    public synchronized List<SessionEntry> load(String sessionId) {
        Path file = file(sessionId);
        if (!infos().containsKey(sessionId) || !Files.exists(file)) {
            return List.of();
        }
        List<SessionEntry> entries = new ArrayList<>();
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            lines.skip(1).forEach(line -> parseEntry(sessionId, line).ifPresent(entries::add));
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取会话文件 " + file, e);
        }
        return entries;
    }

    @Override
    public synchronized void delete(String sessionId) {
        infos().remove(sessionId);
        try {
            Files.deleteIfExists(file(sessionId));
        } catch (IOException e) {
            throw new UncheckedIOException("无法删除会话文件 " + file(sessionId), e);
        }
    }

    private Map<String, SessionInfo> infos() {
        if (infos == null) {
            infos = new LinkedHashMap<>();
            if (Files.isDirectory(directory)) {
                try (Stream<Path> files = Files.list(directory)) {
                    files.filter(f -> f.getFileName().toString().endsWith(".jsonl")).sorted().forEach(this::readHeader);
                } catch (IOException e) {
                    throw new UncheckedIOException("无法读取会话目录 " + directory, e);
                }
            }
        }
        return infos;
    }

    private void readHeader(Path file) {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String first = reader.readLine();
            if (first != null) {
                SessionInfo info = MAPPER.readValue(first, SessionInfo.class);
                infos.put(info.id(), info);
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "跳过无法读取的会话文件 " + file + "：" + e.getMessage());
        }
    }

    private Optional<SessionEntry> parseEntry(String sessionId, String line) {
        try {
            JsonNode node = MAPPER.readTree(line);
            Class<?> type = EVENT_TYPES.get(node.path("type").asText());
            if (type == null) {
                return Optional.empty();
            }
            SessionEvent event = (SessionEvent) MAPPER.treeToValue(node.get("event"), type);
            String agent = node.hasNonNull("agent") ? node.get("agent").asText() : null;
            return Optional.of(new SessionEntry(sessionId, node.get("sequence").asLong(),
                Instant.parse(node.get("at").asText()), agent, event));
        } catch (JsonProcessingException | RuntimeException e) {
            LOG.log(Level.WARNING, "跳过会话 " + sessionId + " 中无法解析的一行：" + e.getMessage());
            return Optional.empty();
        }
    }

    private void write(Path file, JsonNode line, StandardOpenOption mode) {
        try {
            Files.createDirectories(directory);
            Files.writeString(file, MAPPER.writeValueAsString(line) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, mode, StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new UncheckedIOException("无法写入会话文件 " + file, e);
        }
    }

    private Path file(String sessionId) {
        if (!sessionId.matches("[A-Za-z0-9-]+")) {
            throw new IllegalArgumentException("会话 id 只能包含字母、数字和短横线：" + sessionId);
        }
        return directory.resolve(sessionId + ".jsonl");
    }
}
