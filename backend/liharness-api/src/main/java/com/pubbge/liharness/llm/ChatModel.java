package com.pubbge.liharness.llm;

import com.pubbge.liharness.cancel.CancellationToken;

/** 绑定到某个具体模型的对话接口。实现应当是线程安全的，可以并发发起多次调用。 */
public interface ChatModel {

    /**
     * 发起一次调用并返回响应流。连接建立失败时直接抛出，建立之后的失败从流中抛出。
     *
     * @throws ChatException 调用失败
     */
    ChatStream stream(ChatRequest request, CancellationToken cancel);
}
