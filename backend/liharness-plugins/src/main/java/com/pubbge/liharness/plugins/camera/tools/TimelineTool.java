package com.pubbge.liharness.plugins.camera.tools;

import com.pubbge.liharness.plugins.camera.AnalysisText;
import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.Layer;
import com.pubbge.liharness.plugins.camera.model.Level;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.util.List;
import java.util.Optional;

/**
 * camera 事件时间线：按日志顺序列出识别出的事件，可以按层、级别、信号过滤，也可以以某一行为中心看前后。
 * 只包含进入领域模型的事件（命中信号或 WARN 以上），原文用 camera_context 看。
 */
public final class TimelineTool extends CameraTools {

    static final int DEFAULT_LIMIT = 60;
    static final int MAX_LIMIT = 200;

    public TimelineTool(CameraAnalyses analyses) {
        super(analyses);
    }

    @Override
    public String name() {
        return "camera_timeline";
    }

    @Override
    public String description() {
        return "按顺序列出 camera 事件（内核驱动、CamX、CHI、框架、crash），每行带 文件:行号、层、级别和信号。"
            + "可按 layer、min_level、signal 过滤；给出 file 和 line 时以那一行为中心，列出前 before 条、后 after 条。"
            + "注意：logcat 和 dmesg 的时间基准不同，不能直接比较两者的时间。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "analysis_id":{"type":"string"},
              "layer":{"type":"string","enum":["kernel","camx","chi","framework","crash","other"]},
              "min_level":{"type":"string","enum":["verbose","debug","info","warn","error","fatal"],"description":"默认 warn"},
              "signal":{"type":"string","description":"只看某个信号，例如 csid.lane_overflow、crm.sof_freeze"},
              "file":{"type":"string","description":"以这一个文件的某行为中心"},
              "line":{"type":"integer"},
              "before":{"type":"integer","description":"中心之前的事件数，默认 20"},
              "after":{"type":"integer","description":"中心之后的事件数，默认 20"},
              "limit":{"type":"integer","description":"不指定中心时最多返回多少条，默认 60，最多 200"}
            },"required":["analysis_id"]}""";
    }

    @Override
    ToolResult run(ToolArguments arguments, ToolContext context) {
        CameraAnalyses.Analysis analysis = analysis(arguments);
        Optional<Layer> layer = layer(arguments);
        Level minLevel = minLevel(arguments, Level.WARN);
        Optional<String> signal = arguments.optionalString("signal").filter(s -> !s.isBlank()).map(String::strip);
        List<CamEvent> events = analysis.log().events().stream()
            .filter(e -> layer.isEmpty() || e.layer() == layer.get())
            .filter(e -> signal.map(e::is).orElse(e.signal() != null || e.level().atLeast(minLevel)))
            .toList();
        Optional<String> file = arguments.optionalString("file").filter(s -> !s.isBlank());
        List<CamEvent> selected;
        String header;
        if (file.isPresent()) {
            long line = arguments.optionalInteger("line").orElse(1L);
            int center = 0;
            for (int i = 0; i < events.size(); i++) {
                CamEvent e = events.get(i);
                if (e.ref().file().equals(file.get()) && e.ref().line() <= line) {
                    center = i;
                }
            }
            int before = bounded(arguments, "before", 20, MAX_LIMIT);
            int after = bounded(arguments, "after", 20, MAX_LIMIT);
            selected = events.subList(Math.max(0, center - before), Math.min(events.size(), center + after + 1));
            header = "以 " + file.get() + ":" + line + " 附近为中心";
        } else {
            int limit = bounded(arguments, "limit", DEFAULT_LIMIT, MAX_LIMIT);
            selected = events.stream().limit(limit).toList();
            header = "前 " + selected.size() + " 条";
        }
        StringBuilder out = new StringBuilder(header).append("（符合条件的共 ").append(events.size()).append(" 条）：\n");
        selected.forEach(e -> out.append(AnalysisText.event(e)).append('\n'));
        return ToolResult.ok(out.toString());
    }
}
