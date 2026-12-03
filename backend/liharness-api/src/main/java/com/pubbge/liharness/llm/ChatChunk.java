package com.pubbge.liharness.llm;

/** 响应流中的一个片段。 */
public sealed interface ChatChunk {

    /** 正文的一段。 */
    record TextDelta(String text) implements ChatChunk {
    }

    /** 思考过程的一段，不发回给模型。 */
    record ReasoningDelta(String text) implements ChatChunk {
    }

    /**
     * 工具调用的一段。同一个调用的多个片段按 index 归并：id 和 name 只在第一段出现，arguments 分多段到达。
     */
    record ToolCallDelta(int index, String id, String name, String arguments) implements ChatChunk {
    }

    /** 流的最后一个片段。 */
    record Finished(FinishReason reason, TokenUsage usage) implements ChatChunk {
    }
}
