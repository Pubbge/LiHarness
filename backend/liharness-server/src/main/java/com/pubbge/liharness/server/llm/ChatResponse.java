package com.pubbge.liharness.server.llm;

/** 一次模型调用的回复。 */
public record ChatResponse(String text, TokenUsage usage) {

    public ChatResponse {
        text = text == null ? "" : text;
        usage = usage == null ? TokenUsage.ZERO : usage;
    }
}
