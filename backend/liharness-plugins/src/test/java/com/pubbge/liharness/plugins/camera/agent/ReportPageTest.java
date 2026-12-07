package com.pubbge.liharness.plugins.camera.agent;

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

class ReportPageTest {

    @TempDir
    Path dir;

    @Test
    void everyPointCarriesItsLogOrAWarning() throws IOException {
        Path log = Files.writeString(dir.resolve("dmesg.txt"), String.join("\n",
            "[ 1.0] CAM_INFO: CAM-CRM: open: 1 <script>alert(1)</script>",
            "[ 2.0] CAM_ERR: CAM-ISP: cam_ife_csid_irq: 4990 CSID:1 RX_ERROR_LANE1_FIFO_OVERFLOW: Skew",
            "[ 3.0] CAM_ERR: CAM-CRM: __cam_req_mgr_process_sof_freeze: 1800 SOF freeze for session 1 link 0x1") + "\n");
        CameraLog camera = CameraLogLoader.load(List.of(log), Files.createDirectories(dir.resolve("work")));
        Diagnosis diagnosis = Diagnoser.diagnose(camera, Detectors.builtin());
        CameraAnalyses.Analysis analysis = new CameraAnalyses.Analysis("abc", List.of(log), camera, diagnosis, dir,
            CaseSignature.of(camera, diagnosis), List.of());
        CameraReport report = new CameraReport("csi_rx", "kernel/cam_isp/ife_csid", "lane 溢出", List.of(
            new CameraReport.RootCause("csi_lane_overflow", "有证据", 0.8, List.of("dmesg.txt:2"), List.of(), true),
            new CameraReport.RootCause("other", "没证据", 0.2, List.of(), List.of(), false)), List.of("提高 CSID 时钟"), List.of());

        String html = new ReportPage(analysis, report, "4K60 卡住", "测试").render();

        assertTrue(html.contains("<span class=\"ln hit\"><span class=\"no\">2</span>"), "被引用的行要高亮");
        assertTrue(html.contains("没有可核实的日志证据"), "没有证据的观点要明确标出");
        assertTrue(html.contains("&lt;script&gt;"), "日志原文要转义");
        assertFalse(html.contains("<script>alert"), "日志原文要转义");
        assertTrue(html.contains("代码检测结论"));
    }
}
