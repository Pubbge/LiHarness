package com.pubbge.liharness.plugins.camera.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.plugins.camera.CameraAnalyses;
import com.pubbge.liharness.plugins.camera.cases.CaseSignature;
import com.pubbge.liharness.plugins.camera.detect.Detectors;
import com.pubbge.liharness.plugins.camera.detect.Diagnoser;
import com.pubbge.liharness.plugins.camera.detect.Diagnosis;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 逻辑链：每一步的日志证据、代码证据都要核对，报告里要展示原文。 */
class ChainTest {

    @TempDir
    Path dir;

    private CameraAnalyses.Analysis analysis() throws IOException {
        Path log = Files.writeString(dir.resolve("main_log.txt"), String.join("\n",
            "12-07 10:00:00.100  1000  1100 I CamX    : [CORE_CFG][CORE   ] camxsession.cpp:3000 ProcessResults() frame 100 result sent",
            "12-07 10:00:00.133  1000  1100 I CamX    : [CORE_CFG][CORE   ] camxsession.cpp:3000 ProcessResults() frame 101 result sent",
            "12-07 10:00:00.140  2000  2100 E BufferQueueProducer: [SurfaceView] dequeueBuffer: BufferQueue has been abandoned",
            "12-07 10:00:00.141  2000  2100 W CameraApp: render failed, drop frame 101") + "\n");
        CameraLog camera = CameraLogLoader.load(List.of(log), Files.createDirectories(dir.resolve("work")));
        Diagnosis diagnosis = Diagnoser.diagnose(camera, Detectors.builtin());
        return new CameraAnalyses.Analysis("abc", List.of(log), camera, diagnosis, dir, CaseSignature.of(camera, diagnosis),
            List.of());
    }

    private Path source() throws IOException {
        Path src = Files.createDirectories(dir.resolve("src/app"));
        StringBuilder code = new StringBuilder();
        for (int i = 1; i <= 30; i++) {
            code.append(i == 20 ? "    if (!surface.isValid()) { Log.w(TAG, \"render failed, drop frame \" + id); return; }"
                : "    // line " + i).append('\n');
        }
        Files.writeString(src.resolve("Renderer.java"), code);
        return dir.resolve("src");
    }

    private CameraReport report(Path root, String codeRef) {
        return new CameraReport("preview_stuck", "app", "预览卡住", List.of(new CameraReport.RootCause("app_render_drop",
            "应用渲染失败丢帧", 0.85, List.of(), List.of(
                new CameraReport.Step("平台每一帧都正常返回了结果", "observation", List.of("main_log.txt:1", "main_log.txt:2"), List.of(), null),
                new CameraReport.Step("应用侧 Surface 已经被销毁，渲染失败丢帧", "observation", List.of("main_log.txt:3-4"), List.of(), null),
                new CameraReport.Step("代码里 Surface 无效时直接丢弃这一帧", "code", List.of(), List.of(codeRef), null),
                new CameraReport.Step("因此卡住的是应用渲染，不是平台出帧", "inference", List.of(), List.of(), null)),
            null)), List.of(), List.of());
    }

    @Test
    void verifiesLogAndCodeEvidenceOfEveryStep() throws IOException {
        CameraAnalyses.Analysis analysis = analysis();
        Path root = source();
        String code = root.resolve("app/Renderer.java") + ":20";

        EvidenceCheck.Result ok = EvidenceCheck.check(report(root, code), analysis.log(), List.of(root));
        assertFalse(ok.topUnverified());
        assertFalse(ok.topChainIncomplete(), "所有步骤都有证据时链条完整：" + ok.invalid());
        assertTrue(ok.report().rootCauses().get(0).verified());
        assertEquals(0.85, ok.report().rootCauses().get(0).confidence(), 1e-9);

        EvidenceCheck.Result bad = EvidenceCheck.check(report(root, root.resolve("app/Renderer.java") + ":999"), analysis.log(),
            List.of(root));
        assertTrue(bad.topChainIncomplete(), "代码行号不存在时这一步未核实");
        assertTrue(bad.invalid().stream().anyMatch(r -> r.endsWith(":999")));

        EvidenceCheck.Result outside = EvidenceCheck.check(report(root, "/etc/hosts:1"), analysis.log(), List.of(root));
        assertTrue(outside.topChainIncomplete(), "源码目录以外的文件不能当代码证据");
    }

    @Test
    void reportShowsTheChainWithLogAndCode() throws IOException {
        CameraAnalyses.Analysis analysis = analysis();
        Path root = source();
        CameraReport checked = EvidenceCheck.check(report(root, root.resolve("app/Renderer.java") + ":20"), analysis.log(),
            List.of(root)).report();

        String html = new ReportPage(analysis, checked, "预览卡住", "测试", List.of(root)).render();

        assertTrue(html.contains("分析过程"));
        assertTrue(html.contains("<ol class=\"chain\">"));
        assertTrue(html.contains("平台每一帧都正常返回了结果"));
        assertTrue(html.contains("kind code"), "代码步骤要有标记");
        assertTrue(html.contains("<span class=\"ln hit\"><span class=\"no\">20</span>"), "被引用的代码行要高亮");
        assertTrue(html.contains("render failed, drop frame"));
        assertFalse(html.contains("证据未核实"));
    }

    @Test
    void detectorChainEndsWithAnInference() throws IOException {
        Path log = Files.writeString(dir.resolve("dmesg.txt"), String.join("\n",
            "[ 2.0] CAM_ERR: CAM-ISP: cam_ife_csid_irq: 4990 CSID:1 RX_ERROR_LANE1_FIFO_OVERFLOW: Skew",
            "[ 3.0] CAM_ERR: CAM-CRM: __cam_req_mgr_process_sof_freeze: 1800 SOF freeze for session 1 link 0x1") + "\n");
        CameraLog camera = CameraLogLoader.load(List.of(log), Files.createDirectories(dir.resolve("w2")));
        Diagnosis diagnosis = Diagnoser.diagnose(camera, Detectors.builtin());
        List<CameraReport.Step> chain = ChainBuilder.build(diagnosis, diagnosis.top(1).get(0));
        assertTrue(chain.size() >= 2);
        assertEquals("observation", chain.get(0).type());
        assertFalse(chain.get(0).evidence().isEmpty());
        assertEquals("inference", chain.get(chain.size() - 1).type());
    }
}
