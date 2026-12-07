package com.pubbge.liharness.plugins.camera.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.plugins.camera.model.Layer;
import com.pubbge.liharness.plugins.camera.model.Level;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** camera 工具共用的部分：取分析、解析路径和枚举参数。 */
abstract class CameraTools implements Tool {

    static final ObjectMapper MAPPER = new ObjectMapper();

    protected final CameraAnalyses analyses;

    CameraTools(CameraAnalyses analyses) {
        this.analyses = analyses;
    }

    @Override
    public final ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception {
        try {
            return run(arguments, context);
        } catch (IllegalArgumentException e) {
            return ToolResult.error(e.getMessage());
        }
    }

    abstract ToolResult run(ToolArguments arguments, ToolContext context) throws Exception;

    CameraAnalyses.Analysis analysis(ToolArguments arguments) {
        String id = arguments.string("analysis_id");
        return analyses.find(id).orElseThrow(() -> new IllegalArgumentException(
            "没有 id 为 " + id + " 的分析（可能已过期），请先用 camera_analyze 重新分析日志"));
    }

    static Optional<Layer> layer(ToolArguments arguments) {
        return arguments.optionalString("layer").filter(s -> !s.isBlank()).map(s -> {
            try {
                return Layer.valueOf(s.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("layer 只能是 kernel、camx、chi、framework、crash、other");
            }
        });
    }

    static Level minLevel(ToolArguments arguments, Level fallback) {
        return arguments.optionalString("min_level").filter(s -> !s.isBlank()).map(s -> {
            try {
                return Level.valueOf(s.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("min_level 只能是 verbose、debug、info、warn、error、fatal");
            }
        }).orElse(fallback);
    }

    /** 把参数里的路径解析成工作区内的真实路径；~ 展开为主目录，相对路径基于工作区。 */
    static List<Path> paths(ToolArguments arguments, Path workspace) throws IOException {
        JsonNode node = MAPPER.readTree(arguments.raw()).path("paths");
        List<String> raw = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(p -> raw.add(p.asText()));
        } else if (node.isTextual()) {
            raw.add(node.asText());
        }
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("请在 paths 里给出至少一个日志文件、目录或 zip");
        }
        Path root = workspace.toAbsolutePath().normalize().toRealPath();
        List<Path> paths = new ArrayList<>();
        for (String text : raw) {
            String expanded = text.strip();
            if (expanded.equals("~") || expanded.startsWith("~/")) {
                expanded = System.getProperty("user.home") + expanded.substring(1);
            }
            Path path = root.resolve(expanded).normalize();
            if (!Files.exists(path)) {
                throw new IllegalArgumentException("找不到 " + text);
            }
            Path real = path.toRealPath();
            if (!real.startsWith(root)) {
                throw new IllegalArgumentException(text + " 不在工作区 " + root + " 内");
            }
            paths.add(real);
        }
        return paths;
    }

    static int bounded(ToolArguments arguments, String name, int fallback, int max) {
        return (int) Math.max(0, Math.min(max, arguments.optionalInteger(name).orElse((long) fallback)));
    }
}
