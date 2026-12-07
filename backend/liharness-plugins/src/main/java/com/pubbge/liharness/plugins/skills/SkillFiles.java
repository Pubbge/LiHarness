package com.pubbge.liharness.plugins.skills;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.yaml.snakeyaml.Yaml;

/**
 * 读取技能目录。支持两种布局：{@code <目录>/<技能名>/SKILL.md} 和 {@code <目录>/<技能名>.md}。
 * 技能目录为空时，先把随应用发布的示例技能复制进去。
 */
final class SkillFiles {

    private static final System.Logger LOG = System.getLogger(SkillFiles.class.getName());
    private static final List<String> SAMPLES = List.of("report", "code-review");
    static final String SKILL_FILE = "SKILL.md";
    /** 列给模型看的附带文件最多这么多个，再多只说总数 */
    private static final int MAX_LISTED_RESOURCES = 50;

    private SkillFiles() {
    }

    static List<Skill> load(Path directory) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<Skill> skills = new ArrayList<>();
        try (Stream<Path> entries = Files.list(directory)) {
            for (Path entry : entries.sorted().toList()) {
                Path file = Files.isDirectory(entry) ? entry.resolve(SKILL_FILE) : entry;
                if (Files.isRegularFile(file) && file.toString().endsWith(".md")) {
                    String fallback = Files.isDirectory(entry) ? entry.getFileName().toString()
                        : entry.getFileName().toString().replaceFirst("\\.md$", "");
                    try {
                        List<String> resources = Files.isDirectory(entry) ? resources(entry) : List.of();
                        skills.add(parse(Files.readString(file, StandardCharsets.UTF_8), fallback).locatedAt(file, resources));
                    } catch (RuntimeException e) {
                        LOG.log(Level.WARNING, "跳过无法解析的技能 " + file + "：" + e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "无法读取技能目录 " + directory + "：" + e.getMessage());
        }
        return skills;
    }

    static Skill parse(String content, String fallbackName) {
        String text = content.replace("\r\n", "\n");
        Map<?, ?> meta = Map.of();
        String body = text;
        if (text.startsWith("---\n")) {
            int end = text.indexOf("\n---", 4);
            if (end > 0) {
                Object loaded = new Yaml().load(text.substring(4, end));
                meta = loaded instanceof Map<?, ?> map ? map : Map.of();
                int bodyStart = text.indexOf('\n', end + 4);
                body = bodyStart < 0 ? "" : text.substring(bodyStart + 1);
            }
        }
        Object name = meta.get("name");
        Object description = meta.get("description");
        return new Skill(name == null ? fallbackName : String.valueOf(name).strip(),
            description == null ? "" : String.valueOf(description).strip(),
            triggers(meta.get("triggers")), body.strip(), null, List.of());
    }

    /** 技能目录里除 SKILL.md 以外的文件，跳过隐藏文件。 */
    static List<String> resources(Path directory) {
        try (Stream<Path> files = Files.walk(directory, 4)) {
            return files.filter(Files::isRegularFile)
                .map(file -> directory.relativize(file).toString().replace('\\', '/'))
                .filter(path -> !path.equals(SKILL_FILE) && !path.startsWith(".") && !path.contains("/."))
                .sorted()
                .limit(MAX_LISTED_RESOURCES + 1L)
                .toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    static int maxListedResources() {
        return MAX_LISTED_RESOURCES;
    }

    /** 首次使用时放入示例技能，用户可以照着修改或删除。目录里已有任何内容时不做任何事。 */
    static void installSamples(Path directory) {
        try {
            if (Files.isDirectory(directory)) {
                try (Stream<Path> existing = Files.list(directory)) {
                    if (existing.findAny().isPresent()) {
                        return;
                    }
                }
            }
            for (String sample : SAMPLES) {
                try (InputStream in = SkillFiles.class.getResourceAsStream(sample + "/" + SKILL_FILE)) {
                    if (in != null) {
                        Path target = directory.resolve(sample).resolve(SKILL_FILE);
                        Files.createDirectories(target.getParent());
                        Files.write(target, in.readAllBytes());
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("无法创建技能目录 " + directory, e);
        }
    }

    private static List<String> triggers(Object value) {
        if (value instanceof Collection<?> items) {
            return items.stream().map(String::valueOf).map(String::strip).filter(s -> !s.isEmpty()).toList();
        }
        if (value == null) {
            return List.of();
        }
        return Stream.of(String.valueOf(value).split("[,，]")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
}
