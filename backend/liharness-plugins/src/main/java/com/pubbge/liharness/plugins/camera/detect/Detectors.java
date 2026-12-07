package com.pubbge.liharness.plugins.camera.detect;

import java.util.List;

/** 内置检测器。 */
public final class Detectors {

    private Detectors() {
    }

    public static List<Detector> builtin() {
        return List.of(new SensorDetector(), new CsiDetector(), new FrameDetector(), new IspDetector(),
            new CrashDetector(), new RequestDetector(), new AppDetector());
    }
}
