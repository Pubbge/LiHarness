package com.pubbge.liharness.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 把流片段拼装成 {@link ChatResponse}。 */
final class ResponseAccumulator {

    private final StringBuilder text = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private final Map<Integer, PartialToolCall> toolCalls = new TreeMap<>();
    private ChatChunk.Finished finished;

    void add(ChatChunk chunk) {
        if (chunk instanceof ChatChunk.TextDelta delta) {
            text.append(delta.text());
        } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
            reasoning.append(delta.text());
        } else if (chunk instanceof ChatChunk.ToolCallDelta delta) {
            toolCalls.computeIfAbsent(delta.index(), i -> new PartialToolCall()).merge(delta);
        } else if (chunk instanceof ChatChunk.Finished end) {
            finished = end;
        }
    }

    ChatResponse toResponse() {
        if (finished == null) {
            throw new ChatException(ChatException.Kind.PROTOCOL, "响应流在结束标记之前中断");
        }
        List<ToolCall> calls = new ArrayList<>(toolCalls.size());
        toolCalls.values().forEach(partial -> calls.add(partial.toToolCall()));
        return new ChatResponse(text.toString(), reasoning.toString(), calls, finished.reason(), finished.usage());
    }

    private static final class PartialToolCall {

        private String id;
        private String name;
        private final StringBuilder arguments = new StringBuilder();

        void merge(ChatChunk.ToolCallDelta delta) {
            if (delta.id() != null) {
                id = delta.id();
            }
            if (delta.name() != null) {
                name = delta.name();
            }
            if (delta.arguments() != null) {
                arguments.append(delta.arguments());
            }
        }

        ToolCall toToolCall() {
            if (id == null || name == null) {
                throw new ChatException(ChatException.Kind.PROTOCOL, "工具调用缺少 id 或 name");
            }
            return new ToolCall(id, name, arguments.toString());
        }
    }
}
