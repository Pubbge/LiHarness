package com.pubbge.liharness.plugins.camera.agent;

import java.util.List;

/**
 * 分析员（模型）给出的结构化报告。字段名就是要求模型输出的 JSON 字段名。
 *
 * @param category        问题类型，取值见 Category
 * @param module          根因所在模块（目录前缀）
 * @param summary         一两句话的结论
 * @param rootCauses      按可能性排序的根因，最多三个
 * @param nextSteps       建议的确认或修改步骤
 * @param missingEvidence 证据不足时，还需要补抓什么
 */
public record CameraReport(String category, String module, String summary, List<RootCause> rootCauses,
        List<String> nextSteps, List<String> missingEvidence) {

    public CameraReport {
        category = category == null ? "" : category.strip();
        module = module == null ? "" : module.strip();
        summary = summary == null ? "" : summary.strip();
        rootCauses = rootCauses == null ? List.of() : List.copyOf(rootCauses);
        nextSteps = nextSteps == null ? List.of() : List.copyOf(nextSteps);
        missingEvidence = missingEvidence == null ? List.of() : List.copyOf(missingEvidence);
    }

    /**
     * @param cause       根因分类，取值见 Cause；都不合适时写 other
     * @param explanation 针对这份日志的解释
     * @param confidence  0～1
     * @param evidence    证据，每项写成 文件:行号
     * @param verified    证据是否全部经过代码核对，由 {@link EvidenceCheck} 填写，模型不用管
     */
    public record RootCause(String cause, String explanation, double confidence, List<String> evidence, Boolean verified) {

        public RootCause {
            cause = cause == null ? "other" : cause.strip();
            explanation = explanation == null ? "" : explanation.strip();
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
    }
}
