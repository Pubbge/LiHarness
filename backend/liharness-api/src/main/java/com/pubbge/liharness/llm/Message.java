package com.pubbge.liharness.llm;

import java.util.List;
import java.util.Objects;

/**
 * 对话中的一条消息。三种角色使用的字段不同，请用静态工厂创建。
 *
 * @param toolCalls  仅助手消息使用
 * @param toolCallId 仅工具消息使用，对应 {@link ToolCall#id()}
 * @param error      仅工具消息使用，表示工具执行失败
 */
public record Message(Role role, String text, List<ToolCall> toolCalls, String toolCallId, boolean error) {

    public Message {
        Objects.requireNonNull(role, "role");
        text = text == null ? "" : text;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        if (role == Role.TOOL && toolCallId == null) {
            throw new IllegalArgumentException("工具消息必须带 toolCallId");
        }
        if (role != Role.ASSISTANT && !toolCalls.isEmpty()) {
            throw new IllegalArgumentException("只有助手消息可以带工具调用");
        }
    }

    public static Message user(String text) {
        return new Message(Role.USER, text, List.of(), null, false);
    }

    public static Message assistant(String text, List<ToolCall> toolCalls) {
        return new Message(Role.ASSISTANT, text, toolCalls, null, false);
    }

    public static Message toolResult(String toolCallId, String output, boolean error) {
        return new Message(Role.TOOL, output, List.of(), toolCallId, error);
    }
}
