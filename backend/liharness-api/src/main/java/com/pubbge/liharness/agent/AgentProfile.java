package com.pubbge.liharness.agent;

import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.tool.ToolFilter;
import java.util.Objects;

/**
 * 一个角色的定义，通常来自一份 md 文件。它只描述"是谁、能用什么"，怎么运行由驱动它的 {@link Agent} 实现决定。
 *
 * @param model        为 null 时使用全局默认模型
 * @param instructions 角色说明，会成为系统提示词的一部分
 * @param maxSteps     单回合最多调用模型的次数
 */
public record AgentProfile(
        String name, String description, ModelId model, ToolFilter tools, String instructions, int maxSteps) {

    public AgentProfile {
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        tools = tools == null ? ToolFilter.ALL : tools;
        instructions = instructions == null ? "" : instructions;
        if (maxSteps <= 0) {
            throw new IllegalArgumentException("maxSteps 必须为正数");
        }
    }
}
