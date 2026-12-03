package com.pubbge.liharness.plugins.guardrails;

import com.pubbge.liharness.guard.ContentGuard;
import java.util.Optional;

/** 输入长度与敏感词检查，在调用模型之前执行，不消耗 token；输出命中敏感词时整段替换。 */
final class InputOutputGuard implements ContentGuard {

    private final int maxInputLength;
    private final SensitiveWords words;

    InputOutputGuard(int maxInputLength, SensitiveWords words) {
        this.maxInputLength = maxInputLength;
        this.words = words;
    }

    @Override
    public String name() {
        return "sensitive-words";
    }

    @Override
    public Optional<String> checkInput(String input) {
        if (input.length() > maxInputLength) {
            return Optional.of("输入过长（" + input.length() + " > " + maxInputLength + " 字），请精简后重试。");
        }
        return words.find(input).map(w -> "该请求命中敏感规则「" + w + "」，已被输入守卫拦截（确定性规则，没有调用模型）。");
    }

    @Override
    public Optional<String> checkOutput(String answer) {
        return words.find(answer).map(w -> "回答命中敏感规则「" + w + "」");
    }
}
