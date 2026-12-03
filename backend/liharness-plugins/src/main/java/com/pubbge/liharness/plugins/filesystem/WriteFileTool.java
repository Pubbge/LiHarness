package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 整个文件覆盖写入，自动创建父目录。 */
final class WriteFileTool implements Tool {

    @Override
    public String name() {
        return "fs_write";
    }

    @Override
    public String description() {
        return "写入文件（整个文件覆盖，自动创建父目录）。修改已有文件请优先用 fs_edit，避免误覆盖。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "path":{"type":"string","description":"目标文件路径"},
              "content":{"type":"string","description":"完整的文件内容"}},
             "required":["path","content"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path file = WorkspacePaths.resolve(context.workspace(), arguments.string("path"));
        byte[] content = arguments.string("content").getBytes(StandardCharsets.UTF_8);
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, content);
        return ToolResult.ok("已写入 " + content.length + " 字节：" + WorkspacePaths.display(context.workspace(), file));
    }
}
