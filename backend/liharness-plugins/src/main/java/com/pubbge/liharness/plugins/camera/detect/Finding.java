package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import java.util.List;

/**
 * 检测器的一条结论。
 *
 * @param cause      根因分类
 * @param detail     针对这份日志的具体说明，例如“slave 0x20 读回 0x0，期望 0x577”
 * @param confidence 0～1
 * @param evidence   支撑结论的日志行，第一条是最关键的
 * @param anchor     第一条证据对应的事件，用于判断先后；crash 等没有事件时为 null
 * @param detector   产生它的检测器
 */
public record Finding(Cause cause, String detail, double confidence, List<LogRef> evidence, CamEvent anchor,
        String detector) {

    /** 每条结论最多带的证据行 */
    public static final int MAX_EVIDENCE = 8;

    public Finding {
        confidence = Math.max(0, Math.min(1, confidence));
        evidence = evidence.stream().limit(MAX_EVIDENCE).toList();
    }

    Finding withConfidence(double value, String note) {
        return new Finding(cause, note == null ? detail : detail + "（" + note + "）", value, evidence, anchor, detector);
    }

    /** 在日志里的先后位置：用锚点事件的序号，没有锚点时排到最后。 */
    long position() {
        return anchor == null ? Long.MAX_VALUE : anchor.seq();
    }
}
