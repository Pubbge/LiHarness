package com.pubbge.liharness.plugins.camera;

import com.pubbge.liharness.plugins.camera.cases.CaseCard;
import com.pubbge.liharness.plugins.camera.cases.CaseMatcher;
import com.pubbge.liharness.plugins.camera.detect.Finding;
import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import com.pubbge.liharness.plugins.camera.model.Tombstone;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 把分析结果写成给模型看的文字：短、分段、每条结论都带“文件:行号”。 */
public final class AnalysisText {

    /** 概览里列出的结论数 */
    static final int OVERVIEW_FINDINGS = 5;

    private AnalysisText() {
    }

    /** analysis_id、日志文件、事件统计，加上前几条诊断结论。camera_analyze 的返回内容。 */
    public static String overview(CameraAnalyses.Analysis analysis) {
        StringBuilder out = new StringBuilder(header(analysis));
        out.append("\n诊断结论（按可能性排序）：\n");
        List<Finding> top = analysis.diagnosis().top(OVERVIEW_FINDINGS);
        if (top.isEmpty()) {
            out.append("（没有检测器命中。可以用 camera_search 按关键字查找，或 camera_timeline 看错误时间线）\n");
        }
        for (int i = 0; i < top.size(); i++) {
            finding(out, i + 1, top.get(i), false);
        }
        similar(out, analysis);
        return out.toString();
    }

    /** 案例库里的相似案例：当时的根因和修复，以及重合在哪里。 */
    static void similar(StringBuilder out, CameraAnalyses.Analysis analysis) {
        if (analysis.similar().isEmpty()) {
            return;
        }
        out.append("\n相似历史案例（案例库匹配，供参考）：\n");
        for (CaseMatcher.Match m : analysis.similar()) {
            CaseCard c = m.card();
            out.append(String.format(Locale.ROOT, "- %s（相似度 %.2f）%s：根因 [%s] %s", c.id(), m.score(),
                c.title().isEmpty() ? "" : " " + c.title(), c.cause(), c.rootCause()));
            if (!c.fix().isEmpty()) {
                out.append("，修复 ").append(c.fix());
            }
            out.append('\n');
            m.reasons().forEach(r -> out.append("    ").append(r).append('\n'));
        }
    }

    /** analysis_id、日志文件和事件统计，不含结论。 */
    public static String header(CameraAnalyses.Analysis analysis) {
        CameraLog log = analysis.log();
        StringBuilder out = new StringBuilder();
        out.append("analysis_id: ").append(analysis.id()).append("\n\n日志文件：\n");
        for (LogFile file : log.files()) {
            out.append("- ").append(file.name()).append("（").append(file.kind().label()).append("，")
                .append(file.lines()).append(" 行）\n");
        }
        out.append("\n识别出的 camera 事件：").append(log.events().size()).append(" 条；按层：").append(log.layerCounts()).append('\n');
        Map<String, Integer> signals = log.signalCounts();
        if (!signals.isEmpty()) {
            out.append("信号统计：").append(signals).append('\n');
        }
        if (!log.tombstones().isEmpty()) {
            out.append("crash：").append(log.tombstones().size()).append(" 个\n");
        }
        return out.toString();
    }

    public static String findings(CameraAnalyses.Analysis analysis) {
        StringBuilder out = new StringBuilder();
        List<Finding> all = analysis.diagnosis().findings();
        if (all.isEmpty()) {
            return "没有检测器命中。";
        }
        for (int i = 0; i < all.size(); i++) {
            finding(out, i + 1, all.get(i), true);
        }
        for (Tombstone crash : analysis.log().tombstones()) {
            out.append("\ncrash @ ").append(crash.ref().location()).append("：").append(crash.process()).append(' ')
                .append(crash.signal());
            if (!crash.abortMessage().isEmpty()) {
                out.append("，abort：").append(crash.abortMessage());
            }
            out.append('\n');
            crash.frames().stream().limit(12).forEach(f -> out.append("    ").append(f).append('\n'));
        }
        similar(out, analysis);
        return out.toString();
    }

    private static void finding(StringBuilder out, int index, Finding f, boolean verbose) {
        out.append(index).append(". [").append(f.cause().id()).append("] ").append(f.cause().category().id())
            .append(String.format(Locale.ROOT, "，置信度 %.2f", f.confidence()))
            .append(f.cause().symptom() ? "，属于现象" : "").append('\n')
            .append("   ").append(f.detail()).append('\n')
            .append("   含义：").append(f.cause().description()).append('\n')
            .append("   模块：").append(f.cause().module()).append('\n');
        for (LogRef ref : f.evidence()) {
            out.append("   证据 ").append(ref.location()).append("  ").append(ref.text().strip()).append('\n');
        }
        if (verbose) {
            f.cause().nextSteps().forEach(step -> out.append("   下一步：").append(step).append('\n'));
        }
    }

    public static String event(CamEvent e) {
        return e.ref().location() + "  [" + e.layer().name().toLowerCase(Locale.ROOT)
            + (e.component().isEmpty() ? "" : "/" + e.component()) + "] " + e.level()
            + (e.signal() == null ? "" : " <" + e.signal() + ">") + "  " + e.ref().text().strip();
    }
}
