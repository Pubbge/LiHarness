package com.pubbge.liharness.server.llm;

/** 响应流中的一个片段。 */
public sealed interface ChatChunk {

    /** 正文的一段。 */
    record TextDelta(String text) implements ChatChunk {
    }

    /** 思考过程的一段，不发回给模型。 */
    record ReasoningDelta(String text) implements ChatChunk {
    }

    /** 流的最后一个片段。 */
    record Finished(FinishReason reason, TokenUsage usage) implements ChatChunk {
    }
}
