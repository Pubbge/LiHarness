package com.pubbge.liharness.plugins.camera.tools;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 在配置的源码目录里按正则搜索，返回“绝对路径:行号  原文”。最典型的用法是拿日志里的报错文字或函数名找到打印它的代码。
 */
public final class CodeSearchTool implements Tool {

    static final int DEFAULT_MAX = 30;
    static final int MAX = 100;
    static final int MAX_LINE = 240;

    private final SourceCode source;

    public CodeSearchTool(SourceCode source) {
        this.source = source;
    }

    @Override
    public String name() {
        return "camera_code_search";
    }

    @Override
    public String description() {
        return "在 camera 源码目录（" + source.describe() + "）里按正则搜索 C/C++/Java/dts 等源码，返回 路径:行号 和原文。"
            + "用日志里的报错文字、函数名或宏名找到打印它的代码和触发条件。可以用 path 限定在某个子目录。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "pattern":{"type":"string","description":"正则，例如 RX_ERROR_LANE1_FIFO_OVERFLOW 或 cam_sensor_match_id"},
              "path":{"type":"string","description":"只搜路径里包含这段文字的文件，例如 cam_isp 或 camxnode"},
              "max":{"type":"integer","description":"最多返回多少行，默认 30，最多 100"}
            },"required":["pattern"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception {
        if (!source.configured()) {
            return ToolResult.error("没有配置源码目录。请在 settings.yaml 的 plugins.camera.sourceDirectories 里填写 CamX、CHI-CDK、camera-kernel 的目录");
        }
        Pattern pattern;
        try {
            pattern = Pattern.compile(arguments.string("pattern"));
        } catch (PatternSyntaxException e) {
            return ToolResult.error("正则写法有误：" + e.getDescription());
        }
        String only = arguments.optionalString("path").orElse("").strip();
        int max = (int) Math.max(1, Math.min(MAX, arguments.optionalInteger("max").orElse((long) DEFAULT_MAX)));
        StringBuilder out = new StringBuilder();
        int[] hits = {0};
        for (Path root : source.roots()) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    context.cancel().throwIfCancelled();
                    return !dir.equals(root) && SourceCode.SKIPPED.contains(dir.getFileName().toString())
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (hits[0] >= max) {
                        return FileVisitResult.TERMINATE;
                    }
                    if (attrs.size() > SourceCode.MAX_FILE || !SourceCode.searchable(file)
                            || (!only.isEmpty() && !file.toString().contains(only))) {
                        return FileVisitResult.CONTINUE;
                    }
                    search(file, pattern, max, hits, out);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
            if (hits[0] >= max) {
                break;
            }
        }
        if (hits[0] == 0) {
            return ToolResult.ok("源码里没有匹配的行。");
        }
        return ToolResult.ok((hits[0] >= max ? "只列出前 " + max + " 行：\n" : "") + out);
    }

    private static void search(Path file, Pattern pattern, int max, int[] hits, StringBuilder out) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(file),
                StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)))) {
            String line;
            int no = 0;
            while ((line = reader.readLine()) != null && hits[0] < max) {
                no++;
                if (pattern.matcher(line).find()) {
                    hits[0]++;
                    String text = line.strip();
                    out.append(file).append(':').append(no).append("  ")
                        .append(text.length() > MAX_LINE ? text.substring(0, MAX_LINE) + "…" : text).append('\n');
                }
            }
        } catch (IOException e) {
            // 读不了的文件跳过
        } catch (UncheckedIOException e) {
            // 同上
        }
    }
}
