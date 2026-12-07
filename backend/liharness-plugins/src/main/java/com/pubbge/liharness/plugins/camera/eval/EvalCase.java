package com.pubbge.liharness.plugins.camera.eval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.yaml.snakeyaml.Yaml;

/**
 * 评测集里的一道题：一个目录，里面有 logs/（原始日志）、question.md（现象描述）、answer.yaml（标准答案）。
 *
 * <pre>
 * # answer.yaml
 * category: csi_rx                       # 问题类型，取值见 Category
 * module: kernel/cam_isp/ife_csid        # 根因所在模块（目录前缀）
 * cause: csi_lane_overflow               # 根因分类，取值见 Cause
 * root_cause: 一句话写清楚真实根因         # 给人看，也给以后的评分模型用
 * key_evidence:                          # 能证明根因的日志（正则），用来检查有没有找到关键证据
 *   - "LANE1_FIFO_OVERFLOW"
 * </pre>
 */
public record EvalCase(String id, Path directory, String question, Answer answer) {

    public record Answer(String category, String module, String cause, String rootCause, List<String> keyEvidence) {
    }

    public Path logs() {
        return directory.resolve("logs");
    }

    /**
     * 读取目录下的全部题目（每个子目录一道），按名字排序。答案文件是 answer.yaml；
     * 案例库的 case.yaml 字段兼容，带 logs/ 的案例也算一道题，所以案例库可以直接当评测集。
     */
    public static List<EvalCase> loadAll(Path casesDir) throws IOException {
        try (Stream<Path> dirs = Files.list(casesDir)) {
            return dirs.filter(d -> answerFile(d) != null && Files.isDirectory(d.resolve("logs")))
                .sorted().map(EvalCase::load).toList();
        }
    }

    private static Path answerFile(Path dir) {
        for (String name : List.of("answer.yaml", "case.yaml")) {
            if (Files.isRegularFile(dir.resolve(name))) {
                return dir.resolve(name);
            }
        }
        return null;
    }

    static EvalCase load(Path dir) {
        try {
            Object loaded = new Yaml().load(Files.readString(answerFile(dir), StandardCharsets.UTF_8));
            Map<?, ?> map = loaded instanceof Map<?, ?> m ? m : Map.of();
            Path questionFile = dir.resolve("question.md");
            String question = Files.isRegularFile(questionFile) ? Files.readString(questionFile, StandardCharsets.UTF_8).strip() : "";
            Answer answer = new Answer(text(map.get("category")), text(map.get("module")), text(map.get("cause")),
                text(map.get("root_cause")), list(map.get("key_evidence")));
            return new EvalCase(dir.getFileName().toString(), dir, question, answer);
        } catch (IOException e) {
            throw new UncheckedIOException("读取题目 " + dir + " 失败", e);
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).strip();
    }

    private static List<String> list(Object value) {
        if (value instanceof Collection<?> items) {
            return items.stream().map(String::valueOf).toList();
        }
        return value == null ? List.of() : List.of(String.valueOf(value));
    }
}
