package com.pubbge.liharness.plugins.camera.tools;

import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.util.List;

/** 读原始日志某一行前后的原文。 */
public final class ContextTool extends CameraTools {

    static final int MAX_LINES = 200;

    public ContextTool(CameraAnalyses analyses) {
        super(analyses);
    }

    @Override
    public String name() {
        return "camera_context";
    }

    @Override
    public String description() {
        return "读取原始日志中某一行前后的原文（带行号），用于查看一条证据的上下文。before/after 默认各 15 行，合计最多 200 行。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "analysis_id":{"type":"string"},
              "file":{"type":"string"},
              "line":{"type":"integer"},
              "before":{"type":"integer"},
              "after":{"type":"integer"}
            },"required":["analysis_id","file","line"]}""";
    }

    @Override
    ToolResult run(ToolArguments arguments, ToolContext context) {
        CameraAnalyses.Analysis analysis = analysis(arguments);
        String name = arguments.string("file");
        LogFile file = analysis.log().file(name)
            .orElseThrow(() -> new IllegalArgumentException("本次分析里没有文件 " + name));
        int line = (int) arguments.integer("line");
        int before = bounded(arguments, "before", 15, MAX_LINES);
        int after = bounded(arguments, "after", 15, MAX_LINES);
        int from = Math.max(1, line - before);
        int count = Math.min(MAX_LINES, line - from + after + 1);
        List<String> lines = CameraLogLoader.readLines(file.path(), from, count);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            int number = from + i;
            out.append(number == line ? ">" : " ").append(number).append("  ").append(lines.get(i)).append('\n');
        }
        return ToolResult.ok(out.isEmpty() ? "这一行超出了文件范围（共 " + file.lines() + " 行）" : out.toString());
    }
}
