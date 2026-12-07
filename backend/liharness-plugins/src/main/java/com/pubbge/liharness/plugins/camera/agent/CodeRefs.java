package com.pubbge.liharness.plugins.camera.agent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 代码证据的引用：“源码路径:行号”或“源码路径:起始行-结束行”。路径可以是绝对路径，也可以相对某个源码目录。
 * 只接受源码目录（和工作区）里真实存在的文件、范围内的行号。
 */
final class CodeRefs {

    /** 一条代码引用最多展示的行数 */
    static final int MAX_RANGE = 60;
    private static final Pattern REF = Pattern.compile("^(.+?):(\\d+)(?:\\s*-\\s*(\\d+))?$");

    /** 解析后的代码引用。 */
    record CodeRef(String display, Path file, int start, int end) {
    }

    private CodeRefs() {
    }

    static Optional<CodeRef> resolve(String ref, List<Path> roots) {
        String text = ref == null ? "" : ref.strip().replace("`", "");
        Matcher m = REF.matcher(text);
        if (!m.matches()) {
            return Optional.empty();
        }
        String pathText = m.group(1).strip();
        int start = Integer.parseInt(m.group(2));
        int end = m.group(3) == null ? start : Integer.parseInt(m.group(3));
        if (start < 1 || end < start || end - start >= MAX_RANGE) {
            return Optional.empty();
        }
        for (Path file : candidates(pathText, roots)) {
            try {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                Path real = file.toRealPath();
                if (roots.stream().noneMatch(root -> real.startsWith(real(root)))) {
                    continue;
                }
                int lines = countLines(real);
                if (end <= lines) {
                    return Optional.of(new CodeRef(pathText, real, start, end));
                }
            } catch (IOException e) {
                // 读不了就当不存在
            }
        }
        return Optional.empty();
    }

    /** 读取第 from 到 to 行（含）。 */
    static List<String> lines(Path file, int from, int to) {
        List<String> out = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(file),
                StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)))) {
            String line;
            int no = 0;
            while ((line = reader.readLine()) != null && no < to) {
                no++;
                if (no >= from) {
                    out.add(line);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out;
    }

    static int countLines(Path file) throws IOException {
        try (var lines = Files.lines(file, StandardCharsets.ISO_8859_1)) {
            return (int) lines.count();
        }
    }

    private static List<Path> candidates(String pathText, List<Path> roots) {
        String expanded = pathText.startsWith("~/") ? System.getProperty("user.home") + pathText.substring(1) : pathText;
        Path path = Path.of(expanded);
        if (path.isAbsolute()) {
            return List.of(path);
        }
        return roots.stream().map(root -> root.resolve(expanded).normalize()).toList();
    }

    private static Path real(Path root) {
        try {
            return root.toRealPath();
        } catch (IOException e) {
            return root.toAbsolutePath().normalize();
        }
    }
}
