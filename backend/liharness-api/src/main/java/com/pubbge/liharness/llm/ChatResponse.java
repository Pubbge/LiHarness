package com.pubbge.liharness.llm;

import java.util.List;

/** 一次模型调用拼装完成的回复。 */
public record ChatResponse(
        String text, String reasoning, List<ToolCall> toolCalls, FinishReason finishReason, TokenUsage usage) {

    public ChatResponse {
        text = text == null ? "" : text;
        reasoning = reasoning == null ? "" : reasoning;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        usage = usage == null ? TokenUsage.ZERO : usage;
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }
}
