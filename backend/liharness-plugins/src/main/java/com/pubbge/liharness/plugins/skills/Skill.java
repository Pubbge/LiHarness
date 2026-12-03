package com.pubbge.liharness.plugins.skills;

import java.util.List;
import java.util.Locale;

/**
 * 一个技能：front matter 中的 name、description、triggers，加上正文指令。
 *
 * @param triggers 输入中出现任意一个词时激活本技能，不区分大小写
 */
record Skill(String name, String description, List<String> triggers, String body) {

    boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return triggers.stream().anyMatch(t -> !t.isBlank() && lower.contains(t.toLowerCase(Locale.ROOT)));
    }
}
