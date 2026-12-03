package com.pubbge.liharness.plugins.guardrails;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 不区分大小写的敏感词匹配。 */
record SensitiveWords(List<String> words) {

    /** 第一个出现在文本中的敏感词。 */
    Optional<String> find(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return words.stream().filter(w -> !w.isBlank() && lower.contains(w.toLowerCase(Locale.ROOT))).findFirst();
    }
}
