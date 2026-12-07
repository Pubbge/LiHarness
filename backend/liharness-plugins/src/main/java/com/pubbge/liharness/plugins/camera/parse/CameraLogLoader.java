package com.pubbge.liharness.plugins.camera.parse;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Layer;
import com.pubbge.liharness.plugins.camera.model.Level;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import com.pubbge.liharness.plugins.camera.model.LogKind;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import com.pubbge.liharness.plugins.camera.model.Tombstone;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 把用户给的日志（文件、目录、zip 压缩包，例如 bugreport.zip）读成 {@link CameraLog}。
 *
 * <p>只有 camera 相关、且有意义的行（命中信号，或者级别在 WARN 以上）进入领域模型，原文留在磁盘上。
 * 这样几百 MB 的 bugreport 也只占很少的内存，原文由工具按行号读取。
 *
 * <p>挑文件的规则（{@link LogFileFilter}）：直接给出的文件一律读取；目录和压缩包里只读文件名匹配规则的
 * （默认 cam_ 开头的 camera log、main_ 开头的 main log、kernel/dmesg、tombstone、bugreport），
 * 一个都没匹配上时退回读取全部文本文件。.gz 会先解压。读取顺序按种类、再按文件名的自然顺序。
 */
public final class CameraLogLoader {

    /** 进入模型的事件上限，防止 verbose 日志把内存撑爆 */
    static final int MAX_EVENTS = 100_000;
    /** 压缩包里单个条目的解压上限 */
    static final long MAX_ENTRY_BYTES = 512L * 1024 * 1024;
    /** 一个压缩包解压的总上限 */
    static final long MAX_ZIP_BYTES = 2L * 1024 * 1024 * 1024;
    /** 判断是不是二进制文件时读取的字节数 */
    private static final int SNIFF_BYTES = 8192;

    private CameraLogLoader() {
    }

    /**
     * @param inputs  日志文件、目录或 zip
     * @param workDir 解压压缩包用的目录，归本次分析所有
     */
    public static CameraLog load(List<Path> inputs, Path workDir) throws IOException {
        return load(inputs, workDir, LogFileFilter.defaultFilter());
    }

    public static CameraLog load(List<Path> inputs, Path workDir, LogFileFilter filter) throws IOException {
        Map<String, Path> files = new LinkedHashMap<>();
        for (Path input : inputs) {
            if (Files.isRegularFile(input) && !isArchive(input.getFileName().toString())) {
                addFile(input.getFileName().toString(), input, workDir, files);
                continue;
            }
            // 目录或压缩包：先全部收集，再按文件名挑选
            Map<String, Path> found = new LinkedHashMap<>();
            collect(input, workDir, found);
            Map<String, Path> picked = new LinkedHashMap<>();
            found.forEach((name, path) -> {
                if (filter.classify(name) != LogKind.OTHER) {
                    picked.put(name, path);
                }
            });
            (picked.isEmpty() ? found : picked).forEach((name, path) -> files.put(unique(name, files), path));
        }
        List<String> order = new ArrayList<>(files.keySet());
        order.sort(Comparator.comparing((String name) -> filter.classify(name)).thenComparing(LogFileFilter.NATURAL));
        List<LogFile> logFiles = new ArrayList<>();
        List<CamEvent> events = new ArrayList<>();
        List<Tombstone> tombstones = new ArrayList<>();
        long[] seq = {0};
        for (String name : order) {
            logFiles.add(parseFile(name, files.get(name), filter.classify(name), events, tombstones, seq));
        }
        return new CameraLog(logFiles, events, tombstones);
    }

    private static void collect(Path input, Path workDir, Map<String, Path> out) throws IOException {
        if (Files.isDirectory(input)) {
            try (Stream<Path> walk = Files.walk(input, 6)) {
                for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                    String name = input.getFileName() + "/" + input.relativize(file).toString().replace('\\', '/');
                    addFile(name, file, workDir, out);
                }
            }
        } else if (Files.isRegularFile(input)) {
            addFile(input.getFileName().toString(), input, workDir, out);
        } else {
            throw new IOException("找不到日志：" + input);
        }
    }

    private static boolean isArchive(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".zip");
    }

    private static void addFile(String name, Path file, Path workDir, Map<String, Path> out) throws IOException {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".zip")) {
            unzip(name, file, workDir, out);
        } else if (lower.endsWith(".gz")) {
            Path target = workDir.resolve(safe(name.substring(0, name.length() - 3)));
            Files.createDirectories(target.getParent());
            try (InputStream raw = new GZIPInputStream(Files.newInputStream(file));
                    InputStream in = new LimitedInputStream(raw, MAX_ENTRY_BYTES)) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (isText(target)) {
                out.put(unique(name.substring(0, name.length() - 3), out), target);
            }
        } else if (isText(file)) {
            out.put(unique(name, out), file);
        }
    }

    /** 解压 zip 里的文本条目，嵌套的 zip 也展开（bugreport 里常见）。 */
    private static void unzip(String zipName, Path zip, Path workDir, Map<String, Path> out) throws IOException {
        Path target = Files.createDirectories(workDir.resolve(safe(zipName)));
        long total = 0;
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                String entryName = entry.getName().replace('\\', '/');
                if (entry.isDirectory() || entryName.startsWith("__MACOSX/") || entryName.contains("..")) {
                    continue;
                }
                Path file = target.resolve(entryName).normalize();
                if (!file.startsWith(target)) {
                    continue;
                }
                Files.createDirectories(file.getParent());
                long size = copyLimited(in, file);
                total += size;
                if (total > MAX_ZIP_BYTES) {
                    throw new IOException(zipName + " 解压后超过 " + MAX_ZIP_BYTES / 1024 / 1024 + " MB");
                }
                addFile(zipName + "/" + entryName, file, workDir, out);
            }
        }
    }

    private static long copyLimited(InputStream in, Path file) throws IOException {
        try (InputStream limited = new LimitedInputStream(in, MAX_ENTRY_BYTES)) {
            return Files.copy(limited, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static LogFile parseFile(String name, Path path, LogKind kind, List<CamEvent> events,
            List<Tombstone> tombstones, long[] seq) throws IOException {
        TombstoneParser crashes = new TombstoneParser();
        int lineNo = 0;
        try (BufferedReader reader = reader(path)) {
            String line;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                seq[0]++;
                LineParser.Parsed parsed = LineParser.parse(line);
                feedTombstone(crashes, line, parsed, name, lineNo);
                if (parsed == null || events.size() >= MAX_EVENTS) {
                    continue;
                }
                SignalRules.Match match = SignalRules.match(parsed.layer(), parsed.component(), parsed.level(),
                    parsed.message());
                if (match == null && !parsed.level().atLeast(Level.WARN)) {
                    continue;
                }
                events.add(new CamEvent(seq[0], parsed.timeBase(), parsed.time(), parsed.layer(), parsed.level(),
                    parsed.component(), parsed.function(), match == null ? null : match.signal(),
                    match == null ? Map.of() : match.attrs(), parsed.pid(), new LogRef(name, lineNo, line)));
            }
        }
        tombstones.addAll(crashes.finish());
        return new LogFile(name, path, lineNo, Files.size(path), kind);
    }

    /**
     * tombstone 的行有两种来源：logcat 里 DEBUG/libc 标签打印的（去掉前缀后喂入），以及 tombstone 文件、
     * bugreport 里原样的 tombstone 段（整行喂入）。其他进程的 logcat 行不喂，避免把栈打断。
     */
    private static void feedTombstone(TombstoneParser crashes, String line, LineParser.Parsed parsed, String file,
            int lineNo) {
        if (parsed != null && parsed.layer() == Layer.CRASH) {
            crashes.accept(parsed.message(), new LogRef(file, lineNo, line));
        } else if (parsed == null && (crashes.active() || line.contains("*** ***") || line.contains("pid: "))
                && !LineParser.isLogcat(line)) {
            crashes.accept(line, new LogRef(file, lineNo, line));
        }
    }

    /** 宽松的 UTF-8：日志里偶尔有乱码字节，替换掉而不是报错。 */
    public static BufferedReader reader(Path path) throws IOException {
        return new BufferedReader(new InputStreamReader(Files.newInputStream(path), StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)), 1 << 16);
    }

    /** 开头一段没有 NUL 字节就当作文本。 */
    private static boolean isText(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] head = in.readNBytes(SNIFF_BYTES);
            for (byte b : head) {
                if (b == 0) {
                    return false;
                }
            }
            return true;
        }
    }

    private static String unique(String name, Map<String, Path> existing) {
        String candidate = name;
        for (int i = 2; existing.containsKey(candidate); i++) {
            candidate = name + "#" + i;
        }
        return candidate;
    }

    private static String safe(String name) {
        return name.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** 读到上限就报错，防止压缩炸弹。 */
    private static final class LimitedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        LimitedInputStream(InputStream in, long limit) {
            this.in = in;
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                throw new IOException("压缩包里有条目解压后超过 " + MAX_ENTRY_BYTES / 1024 / 1024 + " MB");
            }
            int b = in.read();
            if (b >= 0) {
                remaining--;
            }
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) {
                throw new IOException("压缩包里有条目解压后超过 " + MAX_ENTRY_BYTES / 1024 / 1024 + " MB");
            }
            int n = in.read(buffer, offset, (int) Math.min(length, remaining));
            if (n > 0) {
                remaining -= n;
            }
            return n;
        }

        @Override
        public void close() {
            // 不关闭底层的 ZipInputStream，后面还要读下一个条目
        }
    }

    /** 读取原文：从 from 行开始（含）的 count 行。 */
    public static List<String> readLines(Path path, int from, int count) {
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = reader(path)) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null && lines.size() < count) {
                lineNo++;
                if (lineNo >= from) {
                    lines.add(line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return lines;
    }
}
