package com.pubbge.liharness.llm;

/** 把流片段拼装成 {@link ChatResponse}。 */
final class ResponseAccumulator {

    private final StringBuilder text = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private ChatChunk.Finished finished;

    void add(ChatChunk chunk) {
        if (chunk instanceof ChatChunk.TextDelta delta) {
            text.append(delta.text());
        } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
            reasoning.append(delta.text());
        } else if (chunk instanceof ChatChunk.Finished end) {
            finished = end;
        }
    }

    ChatResponse toResponse() {
        if (finished == null) {
            throw new ChatException(ChatException.Kind.PROTOCOL, "响应流在结束标记之前中断");
        }
        return new ChatResponse(text.toString(), reasoning.toString(), finished.reason(), finished.usage());
    }
}
