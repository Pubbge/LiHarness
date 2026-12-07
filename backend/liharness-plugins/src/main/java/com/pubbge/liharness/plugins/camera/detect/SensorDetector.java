package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.Cause;
import com.pubbge.liharness.plugins.camera.model.Signals;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * sensor 起不来：上电失败、I2C 不应答、id 不匹配。
 *
 * <p>判断依据是 cam_sensor_match_id 打印的“read id / expected id”：读回 0 并且 CCI 报 NACK，说明 sensor 根本没应答；
 * 读回非 0 但不等于期望值，说明通信正常、配置的 id 不对。之后同一个 id 又 probe 成功的，视为重试成功，不报。
 */
public final class SensorDetector implements Detector {

    @Override
    public String name() {
        return "sensor";
    }

    @Override
    public List<Finding> detect(CameraLog log) {
        List<Finding> findings = new ArrayList<>();
        List<CamEvent> nacks = log.signal(Signals.CCI_NACK);
        List<CamEvent> readFails = log.signal(Signals.CCI_READ_FAIL);
        List<CamEvent> powerFails = log.signal(Signals.SENSOR_POWER_FAIL);
        List<CamEvent> probeFails = log.signal(Signals.SENSOR_PROBE_FAIL);

        if (!powerFails.isEmpty()) {
            CamEvent first = powerFails.get(0);
            findings.add(new Finding(Cause.SENSOR_POWER_UP_FAIL,
                "sensor 上电失败：" + first.ref().text().replaceFirst(".*?CAM-\\w+:\\s*", ""),
                Evidence.repeated(0.85, powerFails.size()), Evidence.refs(3, powerFails, probeFails), first, name()));
        }

        Map<Long, List<CamEvent>> readsByExpected = new LinkedHashMap<>();
        for (CamEvent read : log.signal(Signals.SENSOR_ID_READ)) {
            readsByExpected.computeIfAbsent(Evidence.hex(read.attr("expected")), k -> new ArrayList<>()).add(read);
        }
        for (Map.Entry<Long, List<CamEvent>> entry : readsByExpected.entrySet()) {
            long expected = entry.getKey();
            List<CamEvent> reads = entry.getValue();
            CamEvent read = reads.get(0);
            if (probedLater(log, expected, read)) {
                continue;
            }
            long value = Evidence.hex(read.attr("read"));
            if (value == 0) {
                boolean nackSeen = !nacks.isEmpty() || !readFails.isEmpty();
                String slave = readFails.stream().map(e -> e.attr("slave")).filter(s -> !s.isEmpty()).findFirst().orElse("");
                findings.add(new Finding(Cause.SENSOR_I2C_NO_ACK,
                    "读 sensor id 得到 0x0（期望 " + Evidence.hexText(expected) + "）"
                        + (slave.isEmpty() ? "" : "，slave 地址 " + slave) + (nackSeen ? "，CCI 报 NACK / 读失败" : ""),
                    nackSeen ? 0.85 : 0.65, Evidence.refs(2, reads, nacks, readFails, probeFails),
                    firstOf(nacks, readFails, read), name()));
            } else if (value > 0 && value != expected) {
                findings.add(new Finding(Cause.SENSOR_ID_MISMATCH,
                    "读到 sensor id " + Evidence.hexText(value) + "，期望 " + Evidence.hexText(expected),
                    0.85, Evidence.refs(2, reads, probeFails), read, name()));
            }
        }

        if (findings.isEmpty() && !nacks.isEmpty()) {
            // 没有 id 读取的记录，可能是运行中（写曝光、切模式）I2C 失败
            findings.add(new Finding(Cause.SENSOR_I2C_NO_ACK,
                "CCI 报 NACK " + nacks.size() + " 次，没有看到 probe 阶段的 id 读取，可能是运行中写寄存器失败",
                0.5, Evidence.refs(3, nacks, readFails), nacks.get(0), name()));
        }
        return findings;
    }

    /** 读失败之后，同一个 id 又 probe 成功了。 */
    private static boolean probedLater(CameraLog log, long expected, CamEvent read) {
        return log.signal(Signals.SENSOR_PROBE_OK).stream()
            .anyMatch(ok -> ok.seq() > read.seq() && Evidence.hex(ok.attr("id")) == expected);
    }

    private static CamEvent firstOf(List<CamEvent> a, List<CamEvent> b, CamEvent fallback) {
        return Evidence.concat(a, b).stream().findFirst().orElse(fallback);
    }
}
