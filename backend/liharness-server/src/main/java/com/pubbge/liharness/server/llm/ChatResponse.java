package com.pubbge.liharness.server.llm;

/** 一次模型调用拼装完成的回复。 */
public record ChatResponse(String text, String reasoning, FinishReason finishReason, TokenUsage usage) {

    public ChatResponse {
        text = text == null ? "" : text;
        reasoning = reasoning == null ? "" : reasoning;
        usage = usage == null ? TokenUsage.ZERO : usage;
    }
}
