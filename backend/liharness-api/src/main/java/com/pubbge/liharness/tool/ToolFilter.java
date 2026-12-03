package com.pubbge.liharness.tool;

import java.util.Set;

/**
 * 一个 Agent 能使用哪些工具。
 *
 * @param allowed 允许的工具名；为 null 表示不限制
 * @param denied  禁止的工具名，优先于 allowed
 */
public record ToolFilter(Set<String> allowed, Set<String> denied) {

    public static final ToolFilter ALL = new ToolFilter(null, Set.of());

    public ToolFilter {
        allowed = allowed == null ? null : Set.copyOf(allowed);
        denied = denied == null ? Set.of() : Set.copyOf(denied);
    }

    public static ToolFilter only(Set<String> names) {
        return new ToolFilter(names, Set.of());
    }

    public static ToolFilter except(Set<String> names) {
        return new ToolFilter(null, names);
    }

    public boolean permits(String toolName) {
        return !denied.contains(toolName) && (allowed == null || allowed.contains(toolName));
    }
}
