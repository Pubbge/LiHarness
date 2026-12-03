package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 用正则搜索文件内容，返回 {@code 文件:行号: 内容}。跳过大文件和二进制文件。 */
final class GrepTool implements Tool {

    private static final int MAX_RESULTS = 30;
    private static final long MAX_FILE_BYTES = 1_000_000;

    @Override
    public String name() {
        return "fs_grep";
    }

    @Override
    public String description() {
        return "用正则表达式搜索文件内容，返回 文件:行号: 内容，最多 30 条。可以用 glob 只搜某类文件。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "pattern":{"type":"string","description":"正则表达式"},
              "glob":{"type":"string","description":"只搜索文件名匹配的文件，例如 *.java"},
              "path":{"type":"string","description":"从哪个目录开始搜索，默认工作区根目录"}},
             "required":["pattern"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Pattern pattern;
        try {
            pattern = Pattern.compile(arguments.string("pattern"));
        } catch (PatternSyntaxException e) {
            return ToolResult.error("正则表达式不合法：" + e.getDescription());
        }
        Path base = WorkspacePaths.resolve(context.workspace(), arguments.optionalString("path").orElse("."));
        PathMatcher filter = arguments.optionalString("glob")
            .map(g -> FileSystems.getDefault().getPathMatcher("glob:" + g)).orElse(null);
        List<String> hits = new ArrayList<>();
        Files.walkFileTree(base, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                context.cancel().throwIfCancelled();
                return !dir.equals(base) && WorkspacePaths.SKIPPED_DIRECTORIES.contains(dir.getFileName().toString())
                    ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.size() > MAX_FILE_BYTES || (filter != null && !filter.matches(file.getFileName()))) {
                    return FileVisitResult.CONTINUE;
                }
                search(file, pattern, context, hits);
                return hits.size() >= MAX_RESULTS ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        return ToolResult.ok(hits.isEmpty() ? "没有匹配的内容" : String.join("\n", hits));
    }

    private static void search(Path file, Pattern pattern, ToolContext context, List<String> hits) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (MalformedInputException e) {
            return;
        } catch (IOException e) {
            return;
        }
        String name = WorkspacePaths.display(context.workspace(), file);
        for (int i = 0; i < lines.size() && hits.size() < MAX_RESULTS; i++) {
            if (pattern.matcher(lines.get(i)).find()) {
                String line = lines.get(i).strip();
                hits.add(name + ":" + (i + 1) + ": " + (line.length() > 200 ? line.substring(0, 200) + "…" : line));
            }
        }
    }
}
