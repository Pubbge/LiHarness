package com.pubbge.liharness.llm;

/** 解析完成、可以直接调用的模型。 */
public record ResolvedModel(ModelId id, ModelInfo info, ChatModel model) {
}
