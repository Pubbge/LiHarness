package com.pubbge.liharness.plugins.camera.tools;

import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 在原始日志里按正则搜索，结果带 文件:行号，数量有上限。用于检测器没有覆盖到的线索。 */
public final class SearchTool extends CameraTools {

    static final int DEFAULT_MAX = 40;
    static final int MAX = 200;
    static final int MAX_LINE = 300;

    public SearchTool(CameraAnalyses analyses) {
        super(analyses);
    }

    @Override
    public String name() {
        return "camera_search";
    }

    @Override
    public String description() {
        return "在本次分析的原始日志里按正则搜索（不区分大小写），返回 文件:行号 和原文。可以用 file 限定文件。"
            + "适合找检测器没有覆盖的线索，例如某个 request id、某个函数名、某个 sensor 名。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "analysis_id":{"type":"string"},
              "pattern":{"type":"string","description":"正则，例如 request id 252|frameNumber 252"},
              "file":{"type":"string","description":"只搜这个文件（用 camera_analyze 列出的文件名）"},
              "max":{"type":"integer","description":"最多返回多少行，默认 40，最多 200"}
            },"required":["analysis_id","pattern"]}""";
    }

    @Override
    ToolResult run(ToolArguments arguments, ToolContext context) throws IOException {
        CameraAnalyses.Analysis analysis = analysis(arguments);
        Pattern pattern;
        try {
            pattern = Pattern.compile(arguments.string("pattern"), Pattern.CASE_INSENSITIVE);
        } catch (PatternSyntaxException e) {
            return ToolResult.error("正则写法有误：" + e.getDescription());
        }
        String only = arguments.optionalString("file").orElse("");
        int max = bounded(arguments, "max", DEFAULT_MAX, MAX);
        StringBuilder out = new StringBuilder();
        int hits = 0;
        int total = 0;
        for (LogFile file : analysis.log().files()) {
            if (!only.isBlank() && !file.name().equals(only)) {
                continue;
            }
            context.cancel().throwIfCancelled();
            try (BufferedReader reader = CameraLogLoader.reader(file.path())) {
                String line;
                int lineNo = 0;
                while ((line = reader.readLine()) != null) {
                    lineNo++;
                    if (pattern.matcher(line).find()) {
                        total++;
                        if (hits < max) {
                            hits++;
                            String text = line.length() > MAX_LINE ? line.substring(0, MAX_LINE) + "…" : line;
                            out.append(file.name()).append(':').append(lineNo).append("  ").append(text.strip()).append('\n');
                        }
                    }
                }
            }
        }
        if (total == 0) {
            return ToolResult.ok("没有匹配的行。");
        }
        return ToolResult.ok("共 " + total + " 行匹配" + (total > hits ? "，只列出前 " + hits + " 行" : "") + "：\n" + out);
    }
}
