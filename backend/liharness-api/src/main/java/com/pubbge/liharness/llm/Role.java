package com.pubbge.liharness.llm;

/** 消息的发送方。系统提示词不是消息，单独放在 {@link ChatRequest#systemPrompt()}。 */
public enum Role {
    USER,
    ASSISTANT,
    TOOL
}
