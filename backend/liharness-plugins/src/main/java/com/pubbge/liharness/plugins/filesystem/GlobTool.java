package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** 按 glob 模式查找文件，返回相对路径。 */
final class GlobTool implements Tool {

    private static final int MAX_RESULTS = 50;

    @Override
    public String name() {
        return "fs_glob";
    }

    @Override
    public String description() {
        return "按 glob 模式查找文件，例如 **/*.java、docs/*.md。返回相对路径，最多 50 条。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "pattern":{"type":"string","description":"glob 模式，例如 **/*.java"},
              "path":{"type":"string","description":"从哪个目录开始查找，默认工作区根目录"}},
             "required":["pattern"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path base = WorkspacePaths.resolve(context.workspace(), arguments.optionalString("path").orElse("."));
        if (!Files.isDirectory(base)) {
            return ToolResult.error("目录不存在：" + arguments.optionalString("path").orElse("."));
        }
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + arguments.string("pattern"));
        List<String> found = new ArrayList<>();
        Files.walkFileTree(base, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                context.cancel().throwIfCancelled();
                return !dir.equals(base) && WorkspacePaths.SKIPPED_DIRECTORIES.contains(dir.getFileName().toString())
                    ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                Path relative = base.relativize(file);
                if (matcher.matches(relative) || matcher.matches(file.getFileName())) {
                    found.add(WorkspacePaths.display(context.workspace(), file));
                }
                return found.size() > MAX_RESULTS ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        if (found.isEmpty()) {
            return ToolResult.ok("没有匹配的文件");
        }
        String listing = String.join("\n", found.subList(0, Math.min(MAX_RESULTS, found.size())));
        return ToolResult.ok(found.size() > MAX_RESULTS ? listing + "\n…（超过 " + MAX_RESULTS + " 条，请缩小范围）" : listing);
    }
}
