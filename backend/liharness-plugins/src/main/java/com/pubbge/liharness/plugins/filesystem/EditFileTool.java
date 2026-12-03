package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 精确的文本替换。原文必须唯一匹配，否则拒绝执行，防止改错位置。 */
final class EditFileTool implements Tool {

    @Override
    public String name() {
        return "fs_edit";
    }

    @Override
    public String description() {
        return "精确替换文件中的一段文本。old_string 必须在文件中唯一出现（除非 replace_all=true），"
            + "出现 0 次或多次都会拒绝执行。修改已有文件优先用本工具。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "path":{"type":"string","description":"目标文件路径"},
              "old_string":{"type":"string","description":"要替换的原文，必须唯一"},
              "new_string":{"type":"string","description":"替换后的文本"},
              "replace_all":{"type":"boolean","description":"替换所有出现的位置，默认 false"}},
             "required":["path","old_string","new_string"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path file = WorkspacePaths.resolve(context.workspace(), arguments.string("path"));
        if (!Files.isRegularFile(file)) {
            return ToolResult.error("文件不存在：" + arguments.string("path"));
        }
        String oldText = arguments.string("old_string");
        if (oldText.isEmpty()) {
            return ToolResult.error("old_string 不能为空；新建文件请用 fs_write");
        }
        String content = Files.readString(file, StandardCharsets.UTF_8);
        int count = occurrences(content, oldText);
        boolean replaceAll = arguments.bool("replace_all", false);
        if (count == 0) {
            return ToolResult.error("文件中没有找到 old_string，请先用 fs_read 确认原文（注意空格和缩进）");
        }
        if (count > 1 && !replaceAll) {
            return ToolResult.error("old_string 在文件中出现了 " + count + " 次，请包含更多上下文使其唯一，或设置 replace_all=true");
        }
        String updated = replaceAll ? content.replace(oldText, arguments.string("new_string"))
            : content.replaceFirst(Pattern.quote(oldText),
                Matcher.quoteReplacement(arguments.string("new_string")));
        Files.writeString(file, updated, StandardCharsets.UTF_8);
        return ToolResult.ok("已替换 " + (replaceAll ? count : 1) + " 处：" + WorkspacePaths.display(context.workspace(), file));
    }

    private static int occurrences(String text, String part) {
        int count = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) {
            count++;
        }
        return count;
    }
}
