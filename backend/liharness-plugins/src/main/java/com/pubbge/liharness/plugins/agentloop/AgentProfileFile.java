package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.AgentProfile;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.tool.ToolFilter;
import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * 解析角色文件：开头的 YAML front matter 给出 name、description、model、tools、disallowedTools、maxSteps，
 * 正文是角色说明。
 *
 * <pre>
 * ---
 * name: reviewer
 * description: 评审代码改动，只读不写
 * tools: [fs_read, fs_grep]
 * ---
 * 你是一名严格的代码评审者……
 * </pre>
 */
final class AgentProfileFile {

    private static final System.Logger LOG = System.getLogger(AgentProfileFile.class.getName());

    private AgentProfileFile() {
    }

    /**
     * @param fallbackName front matter 没写 name 时使用，通常是文件名
     * @throws ConfigurationException 格式错误
     */
    static AgentProfile parse(String content, String fallbackName, int defaultMaxSteps) {
        String text = content.replace("\r\n", "\n");
        Map<String, Object> meta = Map.of();
        String body = text;
        if (text.startsWith("---\n")) {
            int end = text.indexOf("\n---", 4);
            if (end < 0) {
                throw new ConfigurationException("front matter 缺少结束的 ---");
            }
            meta = frontMatter(text.substring(4, end));
            int bodyStart = text.indexOf('\n', end + 4);
            body = bodyStart < 0 ? "" : text.substring(bodyStart + 1);
        }
        String name = string(meta, "name", fallbackName);
        String model = string(meta, "model", null);
        Object steps = meta.get("maxSteps");
        try {
            return new AgentProfile(name, string(meta, "description", ""),
                model == null ? null : ModelId.parse(model),
                new ToolFilter(names(meta.get("tools")), names(meta.get("disallowedTools"))),
                body.strip(),
                steps instanceof Number n ? n.intValue() : defaultMaxSteps);
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException(e.getMessage(), e);
        }
    }

    /** 读取目录下全部 .md 文件，目录不存在时返回空列表。单个文件出错时跳过并记录日志。 */
    static List<AgentProfile> loadDirectory(Path directory, int defaultMaxSteps) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<AgentProfile> profiles = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".md")).sorted().toList()) {
                String fallback = file.getFileName().toString().replaceFirst("\\.md$", "");
                try {
                    profiles.add(parse(Files.readString(file, StandardCharsets.UTF_8), fallback, defaultMaxSteps));
                } catch (IOException | ConfigurationException e) {
                    LOG.log(Level.WARNING, "跳过角色文件 " + file + "：" + e.getMessage());
                }
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "无法读取角色目录 " + directory + "：" + e.getMessage());
        }
        return profiles;
    }

    private static Map<String, Object> frontMatter(String yaml) {
        try {
            Object loaded = new Yaml().load(yaml);
            if (loaded == null) {
                return Map.of();
            }
            if (loaded instanceof Map<?, ?> map) {
                return map.entrySet().stream().collect(Collectors.toMap(e -> String.valueOf(e.getKey()), Map.Entry::getValue));
            }
            throw new ConfigurationException("front matter 必须是键值对");
        } catch (YAMLException e) {
            throw new ConfigurationException("front matter 不是合法的 YAML：" + e.getMessage(), e);
        }
    }

    private static String string(Map<String, Object> meta, String key, String fallback) {
        Object value = meta.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value).strip();
    }

    private static Set<String> names(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Collection<?> items) {
            return items.stream().map(String::valueOf).collect(Collectors.toSet());
        }
        return Stream.of(String.valueOf(value).split("[,，]")).map(String::strip).filter(s -> !s.isEmpty())
            .collect(Collectors.toSet());
    }
}
