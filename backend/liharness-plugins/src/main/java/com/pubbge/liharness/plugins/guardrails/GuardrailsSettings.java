package com.pubbge.liharness.plugins.guardrails;

import java.util.List;

/**
 * guardrails 插件的配置，对应 settings.yaml 中的 {@code plugins.guardrails}。各项为空时使用默认值。
 *
 * @param maxInputLength         单条输入的最大字符数
 * @param sensitiveWords         命中即拦截的词，不区分大小写
 * @param disabledTools          被禁用的工具名
 * @param approvalTimeoutSeconds 等待用户审批的最长时间，超时视为拒绝
 */
public record GuardrailsSettings(Integer maxInputLength, List<String> sensitiveWords, List<String> disabledTools,
        Integer approvalTimeoutSeconds) {

    static final int MAX_INPUT_LENGTH = 4000;
    static final List<String> SENSITIVE_WORDS = List.of("rm -rf", "删除所有", "drop database", "格式化硬盘", "爆破", "破解密码");
    static final int APPROVAL_TIMEOUT_SECONDS = 120;

    public GuardrailsSettings {
        maxInputLength = maxInputLength == null || maxInputLength <= 0 ? MAX_INPUT_LENGTH : maxInputLength;
        sensitiveWords = sensitiveWords == null ? SENSITIVE_WORDS : List.copyOf(sensitiveWords);
        disabledTools = disabledTools == null ? List.of() : List.copyOf(disabledTools);
        approvalTimeoutSeconds = approvalTimeoutSeconds == null || approvalTimeoutSeconds <= 0
            ? APPROVAL_TIMEOUT_SECONDS : approvalTimeoutSeconds;
    }
}
