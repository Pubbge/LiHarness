package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.Signals;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MIPI 接收链路（CSIPHY → CSID）的错误。每种错误对应驱动里的一类中断：lane FIFO 溢出、CRC/ECC/EOT、VC/DT 未映射、
 * 帧不完整、来自 IFE 的反压。
 */
public final class CsiDetector implements Detector {

    private static final Pattern CSID_INDEX = Pattern.compile("CSID[:\\s]*(\\d+)");

    @Override
    public String name() {
        return "csi";
    }

    @Override
    public List<Finding> detect(CameraLog log) {
        List<Finding> findings = new ArrayList<>();
        add(findings, log, Cause.CSI_LANE_OVERFLOW, 0.8, "lane FIFO 溢出", log.signal(Signals.CSID_LANE_OVERFLOW));
        add(findings, log, Cause.CSI_VC_DT_MISMATCH, 0.8, "收到未映射的 VC/DT", log.signal(Signals.CSID_VC_DT));
        add(findings, log, Cause.CSI_CRC_ECC, 0.75, "MIPI 包校验错误（CRC/ECC/EOT）",
            Evidence.concat(log.signal(Signals.CSID_CRC), log.signal(Signals.CSID_ECC), log.signal(Signals.CSID_EOT)));
        add(findings, log, Cause.CSI_FRAME_SIZE_MISMATCH, 0.7, "帧不完整（unbounded frame）", log.signal(Signals.CSID_UNBOUNDED));
        add(findings, log, Cause.CSID_BACKPRESSURE, 0.7, "CSID 收到 IFE 反压", log.signal(Signals.CSID_BACKPRESSURE));
        if (findings.isEmpty()) {
            add(findings, log, Cause.CSI_CRC_ECC, 0.55, "CSIPHY 报错", log.signal(Signals.CSIPHY_ERROR));
        }
        return findings;
    }

    private void add(List<Finding> findings, CameraLog log, Cause cause, double base, String what, List<CamEvent> events) {
        if (events.isEmpty()) {
            return;
        }
        Set<String> csids = new LinkedHashSet<>();
        Set<String> lanes = new LinkedHashSet<>();
        for (CamEvent e : events) {
            Matcher m = CSID_INDEX.matcher(e.ref().text());
            if (m.find()) {
                csids.add(m.group(1));
            }
            if (!e.attr("lane").isEmpty()) {
                lanes.add(e.attr("lane"));
            }
        }
        String detail = what + " " + events.size() + " 次"
            + (csids.isEmpty() ? "" : "，CSID " + String.join("/", csids))
            + (lanes.isEmpty() ? "" : "，lane " + String.join("/", lanes));
        List<CamEvent> context = Evidence.concat(log.signal(Signals.CSID_FATAL), log.signal(Signals.CSIPHY_ERROR));
        findings.add(new Finding(cause, detail, Evidence.repeated(base, events.size()),
            Evidence.refs(3, events, context), events.get(0), name()));
    }
}
