package com.pubbge.liharness.plugins.camera.tools;

import com.pubbge.liharness.plugins.camera.AnalysisText;
import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;

/** 解析一组日志，跑全部检测器，返回概览和 analysis_id。 */
public final class AnalyzeTool extends CameraTools {

    public AnalyzeTool(CameraAnalyses analyses) {
        super(analyses);
    }

    @Override
    public String name() {
        return "camera_analyze";
    }

    @Override
    public String description() {
        return "分析 camera 问题的日志（logcat、dmesg、tombstone、bugreport.zip 或包含它们的目录）。"
            + "把日志解析成 camera 领域模型（内核驱动、CamX、CHI、框架、crash 各层的事件），运行全部检测器，"
            + "返回 analysis_id、日志概览和按可能性排序的诊断结论（每条都带 文件:行号 证据）。"
            + "后续用 camera_findings / camera_timeline / camera_search / camera_context 深入查看。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "paths":{"type":"array","items":{"type":"string"},"description":"日志文件、目录或 zip 的路径"}
            },"required":["paths"]}""";
    }

    @Override
    ToolResult run(ToolArguments arguments, ToolContext context) throws Exception {
        context.progress("正在解析日志…");
        CameraAnalyses.Analysis analysis = analyses.analyze(paths(arguments, context.workspace()));
        return ToolResult.ok(AnalysisText.overview(analysis));
    }
}
