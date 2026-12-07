package com.pubbge.liharness.plugins.camera.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvidenceCheckTest {

    @TempDir
    Path dir;

    @Test
    void dropsInventedReferencesAndCapsUnverifiedCauses() throws IOException {
        Path log = Files.writeString(dir.resolve("dmesg.txt"),
            "[ 1.0] CAM_ERR: CAM-CRM: __cam_req_mgr_process_sof_freeze: 1800 SOF freeze for session 1 link 0x1\n");
        CameraLog camera = CameraLogLoader.load(List.of(log), Files.createDirectories(dir.resolve("work")));
        CameraReport report = new CameraReport("no_frame", "kernel/cam_req_mgr", "无帧", List.of(
            new CameraReport.RootCause("sof_freeze_no_data", "真的", 0.8, List.of("dmesg.txt:1", "dmesg.txt:99"), List.of(), null),
            new CameraReport.RootCause("csi_lane_overflow", "编的", 0.7, List.of("other.txt:3"), List.of(), null)), List.of(), List.of());

        EvidenceCheck.Result result = EvidenceCheck.check(report, camera);

        assertEquals(List.of("dmesg.txt:99", "other.txt:3"), result.invalid());
        CameraReport.RootCause first = result.report().rootCauses().get(0);
        assertEquals(List.of("dmesg.txt:1"), first.evidence());
        assertTrue(first.verified());
        CameraReport.RootCause second = result.report().rootCauses().get(1);
        assertFalse(second.verified());
        assertTrue(second.confidence() <= EvidenceCheck.UNVERIFIED_CAP);
        assertFalse(result.topUnverified());
    }
}
