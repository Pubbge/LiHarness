package com.pubbge.liharness.llm;

import java.util.List;
import java.util.Objects;

/** 一次模型调用的输入。不包含模型名：{@link ChatModel} 实例已经绑定到具体模型。 */
public record ChatRequest(String systemPrompt, List<Message> messages, int maxOutputTokens) {

    public ChatRequest {
        systemPrompt = systemPrompt == null ? "" : systemPrompt;
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens 必须为正数");
        }
    }
}
