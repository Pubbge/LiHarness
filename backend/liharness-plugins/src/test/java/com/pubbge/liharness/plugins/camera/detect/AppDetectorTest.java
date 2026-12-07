package com.pubbge.liharness.plugins.camera.detect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AppDetectorTest {

    @TempDir
    Path dir;

    private Diagnosis diagnose(String name, String... lines) throws IOException {
        Path log = Files.writeString(dir.resolve(name), String.join("\n", lines) + "\n");
        CameraLog camera = CameraLogLoader.load(List.of(log), Files.createDirectories(dir.resolve("work-" + name)));
        return Diagnoser.diagnose(camera, Detectors.builtin());
    }

    @Test
    void appRenderDropIsTheRootWhenThePlatformIsClean() throws IOException {
        Diagnosis d = diagnose("main_log.txt",
            "12-07 10:15:01.090  4321  4321 I SnapCam : onPause: surfaceDestroyed, releasing SurfaceView@3a7b",
            "12-07 10:15:01.091  4321  4400 E BufferQueueProducer: [SurfaceView#0] dequeueBuffer: BufferQueue has been abandoned",
            "12-07 10:15:01.092  4321  4400 W SnapCam : PreviewRenderer: render failed (surface invalid), drop frame 31");
        Finding top = d.top(1).get(0);
        assertEquals(Cause.APP_RENDER_DROP, top.cause());
        assertTrue(top.confidence() >= 0.7);
        assertEquals(3, top.evidence().size());
    }

    @Test
    void appSymptomsRankBelowPlatformErrors() throws IOException {
        Diagnosis d = diagnose("dmesg_main.txt",
            "12-07 10:15:01.000  4321  4400 W SnapCam : PreviewRenderer: render failed, drop frame 31",
            "12-07 10:15:01.001  4321  4400 E BufferQueueProducer: [SurfaceView#0] queueBuffer: BufferQueue has been abandoned",
            "[ 3.0] CAM_ERR: CAM-CRM: __cam_req_mgr_process_sof_freeze: 1800 SOF freeze for session 1 link 0x1");
        assertTrue(d.top(1).get(0).cause() != Cause.APP_RENDER_DROP);
    }
}
