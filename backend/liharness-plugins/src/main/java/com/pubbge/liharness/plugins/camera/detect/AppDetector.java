package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.Signals;
import java.util.ArrayList;
import java.util.List;

/**
 * 应用或显示侧没有把帧显示出来：Surface 被销毁、BufferQueue 被 abandon、应用渲染失败丢帧。
 *
 * <p>只有平台（内核、CamX、框架）没有出帧相关的错误时，这才可能是根因；平台同时报错时它多半是后果，置信度降低。
 */
public final class AppDetector implements Detector {

    /** 平台侧能解释“没有画面”的信号；出现任何一个，应用侧的现象就更可能是后果 */
    static final List<String> PLATFORM_ERRORS = List.of(Signals.CRM_SOF_FREEZE, Signals.CSID_LANE_OVERFLOW, Signals.CSID_CRC,
        Signals.CSID_VC_DT, Signals.CSID_FATAL, Signals.ISP_BUS_OVERFLOW, Signals.ISP_VIOLATION, Signals.SMMU_FAULT,
        Signals.CAMX_REQUEST_ERROR, Signals.CHI_SEMAPHORE_TIMEOUT, Signals.FW_DRAIN_TIMEOUT, Signals.FW_HAL_DIED,
        Signals.CRASH_FATAL_SIGNAL, Signals.FW_BUFFER_TIMEOUT);

    @Override
    public String name() {
        return "app";
    }

    @Override
    public List<Finding> detect(CameraLog log) {
        List<Finding> findings = new ArrayList<>();
        List<CamEvent> abandoned = log.signal(Signals.DISPLAY_SURFACE_ABANDONED);
        List<CamEvent> drops = log.signal(Signals.APP_RENDER_DROP);
        if (drops.isEmpty() && abandoned.isEmpty()) {
            return findings;
        }
        boolean platformErrors = PLATFORM_ERRORS.stream().anyMatch(log::has);
        StringBuilder detail = new StringBuilder();
        if (!abandoned.isEmpty()) {
            detail.append("Surface 失效/BufferQueue 被 abandon ").append(abandoned.size()).append(" 次");
        }
        if (!drops.isEmpty()) {
            detail.append(detail.isEmpty() ? "" : "，").append("应用渲染失败或丢帧 ").append(drops.size()).append(" 次");
        }
        detail.append(platformErrors ? "；平台侧同时有出帧错误，这里更可能是后果" : "；内核、CamX、框架没有出帧相关的错误");
        double confidence = platformErrors ? 0.3 : (!drops.isEmpty() && !abandoned.isEmpty() ? 0.75 : drops.isEmpty() ? 0.45 : 0.6);
        CamEvent anchor = !abandoned.isEmpty() ? abandoned.get(0) : drops.get(0);
        findings.add(new Finding(Cause.APP_RENDER_DROP, detail.toString(), Evidence.repeated(confidence, drops.size()),
            Evidence.refs(4, abandoned, drops), anchor, name()));
        return findings;
    }
}
