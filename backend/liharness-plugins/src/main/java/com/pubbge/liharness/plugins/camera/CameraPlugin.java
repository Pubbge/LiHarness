package com.pubbge.liharness.plugins.camera;

import com.pubbge.liharness.kernel.ExtensionPoint;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.plugins.agentloop.AgentLoopFactory;
import com.pubbge.liharness.plugins.camera.agent.CameraAgent;
import com.pubbge.liharness.plugins.camera.cases.CaseLibrary;
import com.pubbge.liharness.plugins.camera.agent.CameraAnalyst;
import com.pubbge.liharness.plugins.camera.detect.Detector;
import com.pubbge.liharness.plugins.camera.detect.Detectors;
import com.pubbge.liharness.plugins.camera.tools.AnalyzeTool;
import com.pubbge.liharness.plugins.camera.tools.CodeReadTool;
import com.pubbge.liharness.plugins.camera.tools.CodeSearchTool;
import com.pubbge.liharness.plugins.camera.tools.SourceCode;
import com.pubbge.liharness.plugins.camera.tools.ContextTool;
import com.pubbge.liharness.plugins.camera.tools.FindingsTool;
import com.pubbge.liharness.plugins.camera.tools.SearchTool;
import com.pubbge.liharness.plugins.camera.tools.TimelineTool;
import java.util.Set;

/**
 * Camera 领域插件：把日志解析成 camera 领域模型、运行检测器，并提供
 * <ul>
 *   <li>工具：camera_analyze / camera_findings / camera_timeline / camera_search / camera_context；</li>
 *   <li>Agent：camera（固定流程的问题分析）和 camera-analyst（被 camera 调用的分析员）；</li>
 *   <li>扩展点 {@link #DETECTOR}：其他插件可以注册新的检测器，下一次分析起生效。</li>
 * </ul>
 */
public final class CameraPlugin implements Plugin {

    public static final String ID = "camera";

    /** 检测器扩展点。内置检测器也注册在这里，停用本插件时一并撤销。 */
    public static final ExtensionPoint<Detector> DETECTOR = ExtensionPoint.of("camera-detector", Detector.class);

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "Camera 问题分析：日志领域模型、检测器、分析工具与 camera Agent";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(AgentLoopFactory.class);
    }

    @Override
    public void apply(PluginContext context) {
        for (Detector detector : Detectors.builtin()) {
            context.register(DETECTOR, detector);
        }
        var detectors = context.extensions(DETECTOR);
        CameraSettings settings = context.config().bind(CameraSettings.class);
        CaseLibrary cases = new CaseLibrary(settings.caseDirectory(context.dataDirectory()));
        CameraAnalyses analyses = new CameraAnalyses(context.dataDirectory().resolve("analyses"), detectors::all,
            settings.filter(), cases);
        analyses.cleanStale();
        context.onDispose(analyses::clear);
        context.provide(CameraAnalyses.class, analyses);

        context.register(ExtensionPoints.TOOL, new AnalyzeTool(analyses));
        context.register(ExtensionPoints.TOOL, new FindingsTool(analyses));
        context.register(ExtensionPoints.TOOL, new TimelineTool(analyses));
        context.register(ExtensionPoints.TOOL, new SearchTool(analyses));
        context.register(ExtensionPoints.TOOL, new ContextTool(analyses));
        SourceCode source = new SourceCode(settings.sourceRoots());
        context.register(ExtensionPoints.TOOL, new CodeSearchTool(source));
        context.register(ExtensionPoints.TOOL, new CodeReadTool(source));

        AgentLoopFactory loops = context.service(AgentLoopFactory.class);
        context.register(ExtensionPoints.AGENT, loops.create(CameraAnalyst.profile()));
        context.register(ExtensionPoints.AGENT,
            new CameraAgent(analyses, context.dataDirectory().resolve("reports"), source));
    }
}
