package com.pubbge.liharness.plugins.camera.agent;

import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.model.LogFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 用代码核对模型引用的证据：
 * <ul>
 *   <li>日志引用“文件:行号”必须是本次分析里真实存在的文件和行；</li>
 *   <li>代码引用“源码路径:行号（-行号）”必须是源码目录里真实存在的文件和行（见 {@link CodeRefs}）。</li>
 * </ul>
 * 不存在的引用就是编造，会被删掉。逻辑链里每一步单独核对：非推断步骤一条有效证据都没有时标为未核实。
 * 根因自己的证据和链上证据都没有时，根因标为未核实，置信度压到 0.3 以下。
 */
final class EvidenceCheck {

    /** 没有有效证据的根因，置信度最多这么高 */
    static final double UNVERIFIED_CAP = 0.3;

    record Result(CameraReport report, List<String> invalid) {

        /** 排在第一的根因没有任何有效证据。 */
        boolean topUnverified() {
            return !report.rootCauses().isEmpty() && Boolean.FALSE.equals(report.rootCauses().get(0).verified());
        }

        /** 排在第一的根因没有逻辑链，或者链上有需要证据却没有证据的步骤。 */
        boolean topChainIncomplete() {
            if (report.rootCauses().isEmpty()) {
                return false;
            }
            List<CameraReport.Step> chain = report.rootCauses().get(0).chain();
            return chain.isEmpty() || chain.stream().anyMatch(s -> Boolean.FALSE.equals(s.verified()));
        }
    }

    private EvidenceCheck() {
    }

    static Result check(CameraReport report, CameraLog log) {
        return check(report, log, List.of());
    }

    static Result check(CameraReport report, CameraLog log, List<Path> codeRoots) {
        List<String> invalid = new ArrayList<>();
        List<CameraReport.RootCause> checked = new ArrayList<>();
        for (CameraReport.RootCause cause : report.rootCauses()) {
            List<String> valid = validLogs(cause.evidence(), log, invalid);
            List<CameraReport.Step> chain = new ArrayList<>();
            boolean chainEvidence = false;
            for (CameraReport.Step step : cause.chain()) {
                List<String> logs = validLogs(step.evidence(), log, invalid);
                List<String> code = new ArrayList<>();
                for (String ref : step.code()) {
                    if (CodeRefs.resolve(ref, codeRoots).isPresent()) {
                        code.add(ref.strip());
                    } else {
                        invalid.add(ref);
                    }
                }
                boolean has = !logs.isEmpty() || !code.isEmpty();
                chainEvidence |= has;
                chain.add(new CameraReport.Step(step.claim(), step.type(), logs, code, has || !step.needsEvidence()));
            }
            boolean verified = !valid.isEmpty() || chainEvidence;
            double confidence = verified ? cause.confidence() : Math.min(cause.confidence(), UNVERIFIED_CAP);
            checked.add(new CameraReport.RootCause(cause.cause(), cause.explanation(), confidence, valid, chain, verified));
        }
        return new Result(new CameraReport(report.category(), report.module(), report.summary(), checked,
            report.nextSteps(), report.missingEvidence()), invalid);
    }

    private static List<String> validLogs(List<String> refs, CameraLog log, List<String> invalid) {
        List<String> valid = new ArrayList<>();
        for (String ref : refs) {
            if (resolve(ref, log).isPresent()) {
                valid.add(ref.strip());
            } else {
                invalid.add(ref);
            }
        }
        return valid;
    }

    /** “文件:行号”或“文件:起始行-结束行” → 文件和起始行；文件名里可能有冒号，所以按最后一个冒号拆。 */
    static Optional<Ref> resolve(String ref, CameraLog log) {
        String text = ref == null ? "" : ref.strip().replace("`", "");
        int colon = text.lastIndexOf(':');
        if (colon <= 0) {
            return Optional.empty();
        }
        int line;
        int last;
        String number = text.substring(colon + 1).strip();
        int dash = number.indexOf('-');
        try {
            line = Integer.parseInt((dash > 0 ? number.substring(0, dash) : number).strip());
            last = dash > 0 ? Integer.parseInt(number.substring(dash + 1).strip()) : line;
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        String name = text.substring(0, colon).strip();
        Optional<LogFile> file = log.file(name);
        if (file.isEmpty() || line < 1 || last < line || last > file.get().lines()) {
            return Optional.empty();
        }
        return Optional.of(new Ref(file.get(), line, last));
    }

    record Ref(LogFile file, int line, int last) {
    }
}
