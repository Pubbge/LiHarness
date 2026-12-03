package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** 按行读取文本文件，每行带行号，便于之后用 fs_edit 精确修改。 */
final class ReadFileTool implements Tool {

    private static final int DEFAULT_LIMIT = 200;
    private static final int MAX_CHARS = 20_000;

    @Override
    public String name() {
        return "fs_read";
    }

    @Override
    public String description() {
        return "读取文本文件，返回带行号的内容。大文件用 offset 和 limit 分段读取。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "path":{"type":"string","description":"文件路径，相对路径基于工作区"},
              "offset":{"type":"integer","description":"起始行号，从 1 开始，默认 1"},
              "limit":{"type":"integer","description":"读取的行数，默认 200"}},
             "required":["path"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path file = WorkspacePaths.resolve(context.workspace(), arguments.string("path"));
        if (!Files.isRegularFile(file)) {
            return ToolResult.error("文件不存在：" + arguments.string("path"));
        }
        byte[] bytes = Files.readAllBytes(file);
        for (int i = 0; i < Math.min(bytes.length, 8000); i++) {
            if (bytes[i] == 0) {
                return ToolResult.error("这是二进制文件，不能按文本读取：" + arguments.string("path"));
            }
        }
        List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
        int offset = (int) Math.max(1, arguments.optionalInteger("offset").orElse(1L));
        int limit = (int) Math.max(1, arguments.optionalInteger("limit").orElse((long) DEFAULT_LIMIT));
        if (offset > lines.size() && !lines.isEmpty()) {
            return ToolResult.error("文件只有 " + lines.size() + " 行，offset 超出范围");
        }
        StringBuilder out = new StringBuilder();
        int end = Math.min(lines.size(), offset - 1 + limit);
        for (int i = offset - 1; i < end && out.length() < MAX_CHARS; i++) {
            out.append(i + 1).append('\t').append(lines.get(i)).append('\n');
        }
        if (end < lines.size()) {
            out.append("…（共 ").append(lines.size()).append(" 行，用 offset=").append(end + 1).append(" 继续读取）");
        }
        return ToolResult.ok(out.isEmpty() ? "（空文件）" : out.toString());
    }
}
