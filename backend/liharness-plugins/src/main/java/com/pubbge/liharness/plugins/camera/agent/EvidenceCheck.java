package com.pubbge.liharness.plugins.camera.agent;

import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 用代码核对模型引用的证据：每条“文件:行号”必须是本次分析里真实存在的文件和行。
 * 引用不存在的行就是编造，这样的证据会被删掉；一条有效证据都没有的根因标为未核实，置信度压到 0.3 以下。
 */
final class EvidenceCheck {

    /** 没有有效证据的根因，置信度最多这么高 */
    static final double UNVERIFIED_CAP = 0.3;

    record Result(CameraReport report, List<String> invalid) {

        /** 排在第一的根因没有任何有效证据。 */
        boolean topUnverified() {
            return !report.rootCauses().isEmpty() && Boolean.FALSE.equals(report.rootCauses().get(0).verified());
        }
    }

    private EvidenceCheck() {
    }

    static Result check(CameraReport report, CameraLog log) {
        List<String> invalid = new ArrayList<>();
        List<CameraReport.RootCause> checked = new ArrayList<>();
        for (CameraReport.RootCause cause : report.rootCauses()) {
            List<String> valid = new ArrayList<>();
            for (String ref : cause.evidence()) {
                if (resolve(ref, log).isPresent()) {
                    valid.add(ref.strip());
                } else {
                    invalid.add(ref);
                }
            }
            boolean verified = !valid.isEmpty();
            double confidence = verified ? cause.confidence() : Math.min(cause.confidence(), UNVERIFIED_CAP);
            checked.add(new CameraReport.RootCause(cause.cause(), cause.explanation(), confidence, valid, verified));
        }
        return new Result(new CameraReport(report.category(), report.module(), report.summary(), checked,
            report.nextSteps(), report.missingEvidence()), invalid);
    }

    /** “文件:行号” → 文件和行号；文件名里可能有冒号，所以按最后一个冒号拆。 */
    static Optional<Ref> resolve(String ref, CameraLog log) {
        String text = ref == null ? "" : ref.strip().replace("`", "");
        int colon = text.lastIndexOf(':');
        if (colon <= 0) {
            return Optional.empty();
        }
        int line;
        try {
            line = Integer.parseInt(text.substring(colon + 1).strip());
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        String name = text.substring(0, colon).strip();
        Optional<LogFile> file = log.file(name);
        if (file.isEmpty() || line < 1 || line > file.get().lines()) {
            return Optional.empty();
        }
        return Optional.of(new Ref(file.get(), line));
    }

    record Ref(LogFile file, int line) {
    }
}
