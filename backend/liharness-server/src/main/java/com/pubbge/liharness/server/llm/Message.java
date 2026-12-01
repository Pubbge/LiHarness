package com.pubbge.liharness.server.llm;

import java.util.Objects;

/** 对话中的一条消息。 */
public record Message(Role role, String text) {

    public Message {
        Objects.requireNonNull(role, "role");
        text = text == null ? "" : text;
    }

    public static Message user(String text) {
        return new Message(Role.USER, text);
    }

    public static Message assistant(String text) {
        return new Message(Role.ASSISTANT, text);
    }
}
