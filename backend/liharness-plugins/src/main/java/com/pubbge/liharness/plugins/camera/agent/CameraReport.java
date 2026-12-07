package com.pubbge.liharness.plugins.camera.agent;

import java.util.List;
import java.util.Locale;

/**
 * 分析员（模型）给出的结构化报告。字段名就是要求模型输出的 JSON 字段名。
 *
 * @param category        问题类型，取值见 Category
 * @param module          根因所在模块（目录前缀）
 * @param summary         一两句话的结论
 * @param rootCauses      按可能性排序的根因，最多三个；第一个必须带完整的逻辑链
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
     * @param chain       从现象推到根因的逻辑链，按推理顺序排列
     * @param verified    证据是否经过代码核对，由 {@link EvidenceCheck} 填写，模型不用管
     */
    public record RootCause(String cause, String explanation, double confidence, List<String> evidence, List<Step> chain,
            Boolean verified) {

        public RootCause {
            cause = cause == null ? "other" : cause.strip();
            explanation = explanation == null ? "" : explanation.strip();
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
            chain = chain == null ? List.of() : List.copyOf(chain);
        }
    }

    /**
     * 逻辑链中的一步：一个观点和支撑它的原始证据。
     *
     * @param claim    这一步的观点，例如“平台侧每一帧都正常返回给了框架”
     * @param type     observation（日志里直接看到的事实）、code（读源码得出的结论）、inference（由前面几步推出）
     * @param evidence 日志证据，每项写成 文件:行号
     * @param code     代码证据，每项写成 源码路径:行号 或 源码路径:起始行-结束行
     * @param verified 这一步的证据是否全部核对通过，由 {@link EvidenceCheck} 填写
     */
    public record Step(String claim, String type, List<String> evidence, List<String> code, Boolean verified) {

        public Step {
            claim = claim == null ? "" : claim.strip();
            type = type == null || type.isBlank() ? "observation" : type.strip().toLowerCase(Locale.ROOT);
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
            code = code == null ? List.of() : List.copyOf(code);
        }

        /** 推断步骤可以不带证据（它的依据是前面的步骤），其他步骤必须有。 */
        boolean needsEvidence() {
            return !type.equals("inference");
        }
    }
}
