package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.Signals;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** ISP 与内存：IFE 写总线溢出、输出违例、SMMU page fault。 */
public final class IspDetector implements Detector {

    @Override
    public String name() {
        return "isp";
    }

    @Override
    public List<Finding> detect(CameraLog log) {
        List<Finding> findings = new ArrayList<>();
        List<CamEvent> overflows = log.signal(Signals.ISP_BUS_OVERFLOW);
        if (!overflows.isEmpty()) {
            findings.add(new Finding(Cause.ISP_BUS_OVERFLOW, "IFE 总线溢出 " + overflows.size() + " 次" + ports(overflows),
                Evidence.repeated(0.7, overflows.size()), Evidence.refs(4, overflows), overflows.get(0), name()));
        }
        List<CamEvent> violations = log.signal(Signals.ISP_VIOLATION);
        if (!violations.isEmpty()) {
            findings.add(new Finding(Cause.ISP_BUS_VIOLATION, "IFE 输出违例 " + violations.size() + " 次" + ports(violations),
                Evidence.repeated(0.7, violations.size()), Evidence.refs(4, violations), violations.get(0), name()));
        }
        List<CamEvent> faults = log.signal(Signals.SMMU_FAULT);
        if (!faults.isEmpty()) {
            findings.add(new Finding(Cause.SMMU_PAGE_FAULT, "SMMU page fault " + faults.size() + " 次",
                Evidence.repeated(0.75, faults.size()), Evidence.refs(4, faults), faults.get(0), name()));
        }
        return findings;
    }

    /** 驱动会紧接着打印出问题的端口，例如“RDI 0 violation”“VID Y 1:1 UBWC violation”。 */
    private static String ports(List<CamEvent> events) {
        Set<String> names = new LinkedHashSet<>();
        for (CamEvent e : events) {
            String text = e.ref().text().replaceFirst(".*?CAM-ISP:\\s*\\w+:?\\s*\\d*:?\\s*", "").strip();
            if (text.length() <= 60 && !text.contains("=")) {
                names.add(text);
            }
        }
        return names.isEmpty() ? "" : "：" + String.join("、", names.stream().limit(6).toList());
    }
}
