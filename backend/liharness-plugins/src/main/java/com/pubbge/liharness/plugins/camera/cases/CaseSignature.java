package com.pubbge.liharness.plugins.camera.cases;

import com.pubbge.liharness.plugins.camera.detect.Diagnosis;
import com.pubbge.liharness.plugins.camera.detect.Finding;
import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import com.pubbge.liharness.plugins.camera.model.Signals;
import com.pubbge.liharness.plugins.camera.model.Tombstone;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一个 bug 的错误特征，用来和案例库比对：
 *
 * @param signals  出现过的信号（去掉 SOF/EOF 这类正常打印和过于笼统的信号）
 * @param primary  诊断排在第一的根因分类（跳过现象类），代表问题的本质；没有时为空
 * @param attrs    关键字段：sensor id、slave 地址、CSID 编号、lane、ISP 端口、crash 栈顶函数等
 * @param keyLines 关键日志行的原文（最多 {@link #MAX_KEY_LINES} 行），比对时会先归一化
 */
public record CaseSignature(Set<String> signals, String primary, Map<String, String> attrs, List<String> keyLines) {

    static final int MAX_KEY_LINES = 10;

    /** 每个出问题的 bug 都会带上的现象类信号：区分度低，匹配时权重小 */
    static final Set<String> SYMPTOM_SIGNALS = Set.of(Signals.CAMX_REQUEST_ERROR, Signals.CHI_SEMAPHORE_TIMEOUT,
        Signals.FW_DRAIN_TIMEOUT, Signals.FW_SERIOUS_ERROR, Signals.FW_HAL_DIED, Signals.CRM_SOF_FREEZE,
        Signals.CSID_FATAL, Signals.SENSOR_PROBE_FAIL);
    /** 不进入特征的信号：正常打印，或者太笼统 */
    static final Set<String> IGNORED_SIGNALS = Set.of(Signals.CSID_SOF, Signals.CSID_EOF, Signals.SENSOR_PROBE_OK,
        Signals.CAMX_ERROR);

    private static final Pattern CSID = Pattern.compile("CSID[:\\s]*(\\d+)");
    private static final Pattern FRAME_FUNCTION = Pattern.compile("\\(([^()+]+(?:\\([^)]*\\))?)(?:\\+\\d+)?\\)\\s*$");

    public CaseSignature {
        signals = signals == null ? Set.of() : Set.copyOf(signals);
        primary = primary == null ? "" : primary;
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
        keyLines = keyLines == null ? List.of() : List.copyOf(keyLines);
    }

    /** 从一次分析里提取特征。 */
    public static CaseSignature of(CameraLog log, Diagnosis diagnosis) {
        Set<String> signals = new LinkedHashSet<>();
        log.signalCounts().keySet().stream().filter(s -> !IGNORED_SIGNALS.contains(s)).forEach(signals::add);
        if (log.tombstones().stream().anyMatch(Tombstone::cameraRelated)) {
            signals.add(Signals.CRASH_FATAL_SIGNAL);
        }
        String primary = diagnosis.findings().stream().filter(f -> !f.cause().symptom())
            .map(f -> f.cause().id()).findFirst().orElse("");
        List<String> keyLines = new ArrayList<>();
        for (Finding f : diagnosis.top(3)) {
            for (LogRef ref : f.evidence()) {
                if (keyLines.size() < MAX_KEY_LINES && !keyLines.contains(ref.text().strip())) {
                    keyLines.add(ref.text().strip());
                }
            }
        }
        return new CaseSignature(signals, primary, attrs(log), keyLines);
    }

    private static Map<String, String> attrs(CameraLog log) {
        Map<String, String> attrs = new LinkedHashMap<>();
        log.first(Signals.SENSOR_ID_READ).ifPresent(e -> {
            attrs.put("sensor_id", hex(e.attr("expected")));
            attrs.put("sensor_read", hex(e.attr("read")));
        });
        log.signal(Signals.CCI_READ_FAIL).stream().map(e -> e.attr("slave")).filter(s -> !s.isEmpty()).findFirst()
            .ifPresent(s -> attrs.put("slave", hex(s)));
        for (String signal : List.of(Signals.CSID_LANE_OVERFLOW, Signals.CSID_VC_DT, Signals.CSID_CRC, Signals.CSID_BACKPRESSURE)) {
            for (CamEvent e : log.signal(signal)) {
                Matcher m = CSID.matcher(e.ref().text());
                if (m.find()) {
                    attrs.putIfAbsent("csid", m.group(1));
                }
                if (!e.attr("lane").isEmpty()) {
                    attrs.putIfAbsent("lane", e.attr("lane"));
                }
            }
        }
        Set<String> ports = new TreeSet<>();
        for (String signal : List.of(Signals.ISP_BUS_OVERFLOW, Signals.ISP_VIOLATION)) {
            for (CamEvent e : log.signal(signal)) {
                String text = e.ref().text().replaceFirst(".*?CAM-ISP:\\s*\\w+:?\\s*\\d*:?\\s*", "").strip();
                if (text.length() <= 60 && !text.contains("=")) {
                    ports.add(normalize(text));
                }
            }
        }
        if (!ports.isEmpty()) {
            attrs.put("isp_port", String.join(",", ports));
        }
        log.tombstones().stream().filter(Tombstone::cameraRelated).findFirst().ifPresent(t -> {
            attrs.put("crash_signal", t.signal());
            String frame = t.topCameraFrame();
            Matcher m = FRAME_FUNCTION.matcher(frame);
            attrs.put("crash_function", m.find() ? m.group(1).strip() : frame.replaceAll("#\\d+\\s*", "").strip());
        });
        if (!attrs.containsKey("crash_signal")) {
            log.first(Signals.CRASH_FATAL_SIGNAL).ifPresent(e -> attrs.put("crash_signal", e.attr("signame")));
        }
        log.first(Signals.CAMX_REQUEST_ERROR).ifPresent(e -> attrs.put("camx_error_type", e.attr("type")));
        attrs.values().removeIf(v -> v == null || v.isBlank());
        return attrs;
    }

    private static String hex(String value) {
        String v = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (v.startsWith("0x")) {
            v = v.substring(2);
        }
        v = v.replaceFirst("^0+(?=.)", "");
        return v.isEmpty() ? "" : "0x" + v;
    }

    /**
     * 归一化一行日志：去掉时间戳、进程号、地址和数字，只留下“说了什么”。两个 bug 的同一类报错，归一化后应该相同。
     */
    static String normalize(String line) {
        String s = line;
        s = s.replaceFirst("^\\s*\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+\\s+\\d+\\s+\\d+\\s+[VDIWEFA]\\s+", "");
        s = s.replaceFirst("^\\s*\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d+\\s+\\d+-\\d+\\s+", "");
        s = s.replaceAll("\\[\\s*\\d+\\.\\d+\\]", "");
        s = s.replaceAll("(?i)0x[0-9a-f]+", "0x#");
        s = s.replaceAll("\\b[0-9a-f]{8,}\\b", "#");
        s = s.replaceAll("\\d+", "#");
        s = s.replaceAll("\\s+", " ");
        return s.strip().toLowerCase(Locale.ROOT);
    }
}
