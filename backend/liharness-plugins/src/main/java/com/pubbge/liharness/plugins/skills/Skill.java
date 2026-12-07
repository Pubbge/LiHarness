package com.pubbge.liharness.plugins.skills;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * 一个技能：front matter 中的 name、description、triggers，加上正文指令。
 *
 * @param triggers  输入中出现任意一个词时激活本技能，不区分大小写
 * @param file      技能文件（{@code SKILL.md} 或 {@code <名字>.md}）；解析文本得到、还没落盘时为 null
 * @param resources 与 SKILL.md 同目录的其他文件（脚本、参考资料、模板），相对技能目录的路径
 */
record Skill(String name, String description, List<String> triggers, String body, Path file, List<String> resources) {

    Skill {
        triggers = List.copyOf(triggers);
        resources = resources == null ? List.of() : List.copyOf(resources);
    }

    boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return triggers.stream().anyMatch(t -> !t.isBlank() && lower.contains(t.toLowerCase(Locale.ROOT)));
    }

    /** 技能自己的目录。单文件布局（{@code <名字>.md}）没有目录，返回 null。 */
    Path directory() {
        return file != null && file.getFileName().toString().equals(SkillFiles.SKILL_FILE) ? file.getParent() : null;
    }

    Skill locatedAt(Path file, List<String> resources) {
        return new Skill(name, description, triggers, body, file, resources);
    }
}
