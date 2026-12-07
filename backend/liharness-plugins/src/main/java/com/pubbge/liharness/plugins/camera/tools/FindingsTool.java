package com.pubbge.liharness.plugins.camera.tools;

import com.pubbge.liharness.plugins.camera.AnalysisText;
import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;

/** 全部诊断结论的详情：含义、模块、证据和下一步怎么确认，以及 crash 的调用栈。 */
public final class FindingsTool extends CameraTools {

    public FindingsTool(CameraAnalyses analyses) {
        super(analyses);
    }

    @Override
    public String name() {
        return "camera_findings";
    }

    @Override
    public String description() {
        return "列出一次分析的全部诊断结论（不止前五条），每条带根因分类、含义、所属模块、证据行和下一步确认方法；有 crash 时附上调用栈。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"analysis_id":{"type":"string"}},"required":["analysis_id"]}""";
    }

    @Override
    ToolResult run(ToolArguments arguments, ToolContext context) {
        return ToolResult.ok(AnalysisText.findings(analysis(arguments)));
    }
}
