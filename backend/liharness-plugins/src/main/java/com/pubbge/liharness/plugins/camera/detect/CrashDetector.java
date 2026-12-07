package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import com.pubbge.liharness.plugins.camera.model.Signals;
import com.pubbge.liharness.plugins.camera.model.Tombstone;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** camera 相关进程的 native crash，以及框架看到 HAL 进程死掉。 */
public final class CrashDetector implements Detector {

    @Override
    public String name() {
        return "crash";
    }

    @Override
    public List<Finding> detect(CameraLog log) {
        List<Finding> findings = new ArrayList<>();
        List<CamEvent> fatal = log.signal(Signals.CRASH_FATAL_SIGNAL).stream().filter(CrashDetector::cameraProcess).toList();
        Tombstone crash = log.tombstones().stream().filter(Tombstone::cameraRelated).findFirst().orElse(null);
        if (crash != null) {
            List<LogRef> evidence = new ArrayList<>(crash.keyLines());
            if (evidence.isEmpty()) {
                evidence.add(crash.ref());
            }
            fatal.stream().limit(1).forEach(e -> evidence.add(0, e.ref()));
            String detail = crash.process() + " 收到 " + (crash.signal().isEmpty() ? "致命信号" : crash.signal())
                + (crash.abortMessage().isEmpty() ? "" : "，abort：" + crash.abortMessage())
                + (crash.topCameraFrame().isEmpty() ? "" : "，栈：" + crash.topCameraFrame());
            findings.add(new Finding(Cause.NATIVE_CRASH, detail, 0.9, evidence, fatal.isEmpty() ? null : fatal.get(0), name()));
        } else if (!fatal.isEmpty()) {
            CamEvent first = fatal.get(0);
            findings.add(new Finding(Cause.NATIVE_CRASH,
                first.attr("process") + " 收到 " + first.attr("signame") + "（没有找到对应的 tombstone，栈需要另外取）",
                0.8, Evidence.refs(3, fatal), first, name()));
        }
        List<CamEvent> died = log.signal(Signals.FW_HAL_DIED);
        if (!died.isEmpty()) {
            findings.add(new Finding(Cause.HAL_DIED, "框架报告 HAL 连接断开 " + died.size() + " 次",
                0.6, Evidence.refs(3, died), died.get(0), name()));
        }
        return findings;
    }

    private static boolean cameraProcess(CamEvent event) {
        String text = event.ref().text().toLowerCase(Locale.ROOT);
        return text.contains("camera") || text.contains("camx") || text.contains("provider");
    }
}
