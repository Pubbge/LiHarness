package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CameraLog;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运行全部检测器，并排出主次：
 * <ol>
 *   <li>同一种根因只保留置信度最高的一条；</li>
 *   <li>有真正的根因候选时，现象类结论（超时、HAL 死掉、出过帧后 SOF 停了）降权，并注明“可能是后果”；</li>
 *   <li>按置信度从高到低，置信度相近（差 0.1 以内）时先出现的排前面——最早的错误更可能是源头。</li>
 * </ol>
 */
public final class Diagnoser {

    private static final System.Logger LOG = System.getLogger(Diagnoser.class.getName());
    /** 现象类结论在有根因候选时乘的系数 */
    static final double SYMPTOM_PENALTY = 0.5;

    private Diagnoser() {
    }

    public static Diagnosis diagnose(CameraLog log, List<? extends Detector> detectors) {
        List<Finding> all = new ArrayList<>();
        for (Detector detector : detectors) {
            try {
                all.addAll(detector.detect(log));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "检测器 " + detector.name() + " 出错", e);
            }
        }
        Map<Object, Finding> best = new LinkedHashMap<>();
        for (Finding finding : all) {
            best.merge(finding.cause(), finding, (a, b) -> b.confidence() > a.confidence() ? b : a);
        }
        List<Finding> findings = new ArrayList<>(best.values());
        boolean hasRoot = findings.stream().anyMatch(f -> !f.cause().symptom() && f.confidence() >= 0.5);
        if (hasRoot) {
            findings.replaceAll(f -> f.cause().symptom()
                ? f.withConfidence(f.confidence() * SYMPTOM_PENALTY, "可能是前面错误的后果") : f);
        }
        findings.sort(ORDER);
        return new Diagnosis(findings);
    }

    private static final Comparator<Finding> ORDER = (a, b) -> {
        if (Math.abs(a.confidence() - b.confidence()) > 0.1) {
            return Double.compare(b.confidence(), a.confidence());
        }
        if (a.position() != b.position()) {
            return Long.compare(a.position(), b.position());
        }
        return Double.compare(b.confidence(), a.confidence());
    };
}
