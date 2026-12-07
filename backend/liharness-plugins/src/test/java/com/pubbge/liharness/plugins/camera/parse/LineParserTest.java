package com.pubbge.liharness.plugins.camera.parse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.pubbge.liharness.plugins.camera.model.Layer;
import com.pubbge.liharness.plugins.camera.model.Level;
import com.pubbge.liharness.plugins.camera.model.Signals;
import org.junit.jupiter.api.Test;

/** 日志行格式与信号识别。样例行取自开源 camera-kernel 驱动和 CamX/CHI、cameraserver 的真实打印格式。 */
class LineParserTest {

    @Test
    void parsesKernelLinesFromDmesgAndJournal() {
        LineParser.Parsed p = LineParser.parse(
            "[ 1420.000213] CAM_ERR: CAM-CRM: __cam_req_mgr_process_sof_freeze: 1800 SOF freeze for session 8520192 link 0xb50105");
        assertEquals(Layer.KERNEL, p.layer());
        assertEquals(Level.ERROR, p.level());
        assertEquals("CAM-CRM", p.component());
        assertEquals(1420.000213, p.time(), 1e-9);
        assertEquals(Signals.CRM_SOF_FREEZE, signal(p));

        LineParser.Parsed journal = LineParser.parse(
            "Apr 24 13:55:58 m0054 kernel: [68157.946997] CAM_ERR: CAM-CCI: cam_cci_irq: 264 Base:        pK-error, M1_Q1 NACK ERROR: 0x40000000");
        assertEquals(Signals.CCI_NACK, signal(journal));
    }

    @Test
    void extractsSensorIdAndCsidDetails() {
        LineParser.Parsed id = LineParser.parse("[ 7.758405] CAM_WARN: CAM-SENSOR: cam_sensor_match_id: 811: read id: 0x0 expected id 0x577:");
        SignalRules.Match match = SignalRules.match(id.layer(), id.component(), id.level(), id.message());
        assertEquals(Signals.SENSOR_ID_READ, match.signal());
        assertEquals("0x0", match.attrs().get("read"));
        assertEquals("0x577", match.attrs().get("expected"));

        assertEquals(Signals.CSID_LANE_OVERFLOW, signal(LineParser.parse(
            "[ 110.3] CAM_ERR: CAM-ISP: cam_ife_csid_irq: 4990 CSID:1 RX_ERROR_LANE1_FIFO_OVERFLOW: Skew/Less Data on lanes/ Slow csid clock:400000000Hz")));
        assertEquals(Signals.CSID_BACKPRESSURE, signal(LineParser.parse(
            "[ 9.1] CAM_ERR: CAM-ISP: cam_ife_csid_irq: 5001 CSID:0 RX_ERROR_TPG_FIFO_OVERFLOW: Backpressure from IFE")));
    }

    @Test
    void parsesCamxChiAndFrameworkLogcat() {
        LineParser.Parsed camx = LineParser.parse("12-20 11:33:38.664 801 1392 E CamX : [ERROR][PPROC ] camxbpsnode.cpp:1174 ExecuteProcessRequest() BPS failed");
        assertEquals(Layer.CAMX, camx.layer());
        assertEquals("PPROC", camx.component());
        assertEquals("ExecuteProcessRequest", camx.function());
        assertEquals(Signals.CAMX_ERROR, signal(camx));

        LineParser.Parsed studio = LineParser.parse(
            "2024-02-23 23:04:30.754 21733-21739 CamX                    ven...re.camera.provider-service_64  E  [ERROR][CORE   ] camxpipeline.cpp:5957 CSLMessageHandler() request id 252, error type = 5, device handle = 8061192, resource index = 0");
        assertEquals(Signals.CAMX_REQUEST_ERROR, signal(studio));

        LineParser.Parsed chi = LineParser.parse(
            "12-07 10:00:01.000  1200  1462 E CHIUSECASE: [ERROR  ] chxutils.cpp:459 WaitForSemaphore() Waited for Semaphore timed out 3198 ms");
        assertEquals(Layer.CHI, chi.layer());
        assertEquals(Signals.CHI_SEMAPHORE_TIMEOUT, signal(chi));

        LineParser.Parsed fw = LineParser.parse(
            "12-10 09:51:35.578   570  9921 E Camera3-Device: Camera 0: configureStreamsLocked: Set of requested inputs/outputs not supported by HAL");
        assertEquals(Signals.FW_CONFIG_UNSUPPORTED, signal(fw));
    }

    @Test
    void ignoresUnrelatedLines() {
        assertNull(LineParser.parse("12-07 10:00:01.000  900  901 I ActivityManager: Start proc 5521:com.example"));
        assertNull(LineParser.parse("[   1.0] usb 1-1: new high-speed USB device"));
    }

    private static String signal(LineParser.Parsed p) {
        SignalRules.Match m = SignalRules.match(p.layer(), p.component(), p.level(), p.message());
        return m == null ? null : m.signal();
    }
}
