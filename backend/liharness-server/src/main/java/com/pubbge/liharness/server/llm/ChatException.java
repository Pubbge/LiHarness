package com.pubbge.liharness.server.llm;

/** 模型调用失败。消息面向用户，说明失败的原因。 */
public final class ChatException extends RuntimeException {

    public ChatException(String message) {
        super(message);
    }

    public ChatException(String message, Throwable cause) {
        super(message, cause);
    }
}
