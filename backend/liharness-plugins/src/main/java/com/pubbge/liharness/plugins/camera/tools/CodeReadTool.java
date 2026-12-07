package com.pubbge.liharness.plugins.camera.tools;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 读取源码目录里某个文件的一段，带行号。引用代码证据前先用它确认行号。 */
public final class CodeReadTool implements Tool {

    static final int MAX_LINES = 200;

    private final SourceCode source;

    public CodeReadTool(SourceCode source) {
        this.source = source;
    }

    @Override
    public String name() {
        return "camera_code_read";
    }

    @Override
    public String description() {
        return "读取 camera 源码目录里的文件，返回带行号的内容（一次最多 200 行）。引用代码证据（路径:行号）前用它确认行号和内容。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "path":{"type":"string","description":"源码文件的绝对路径（camera_code_search 返回的路径）"},
              "start":{"type":"integer","description":"起始行，默认 1"},
              "lines":{"type":"integer","description":"读多少行，默认 80，最多 200"}
            },"required":["path"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path file = Path.of(arguments.string("path").strip());
        if (!file.isAbsolute() || !Files.isRegularFile(file)) {
            return ToolResult.error("找不到文件 " + file + "，请用 camera_code_search 返回的绝对路径");
        }
        Path real = file.toRealPath();
        boolean inside = source.roots().stream().anyMatch(root -> {
            try {
                return real.startsWith(root.toRealPath());
            } catch (IOException e) {
                return false;
            }
        });
        if (!inside) {
            return ToolResult.error(file + " 不在配置的源码目录里");
        }
        int start = (int) Math.max(1, arguments.optionalInteger("start").orElse(1L));
        int count = (int) Math.max(1, Math.min(MAX_LINES, arguments.optionalInteger("lines").orElse(80L)));
        StringBuilder out = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(Files.newInputStream(real),
                StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)))) {
            String line;
            int no = 0;
            while ((line = reader.readLine()) != null && no < start + count - 1) {
                no++;
                if (no >= start) {
                    out.append(no).append("  ").append(line).append('\n');
                }
            }
        }
        return ToolResult.ok(out.isEmpty() ? "起始行超出了文件范围" : out.toString());
    }
}
