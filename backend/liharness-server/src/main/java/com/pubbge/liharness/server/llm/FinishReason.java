package com.pubbge.liharness.server.llm;

/** 模型停止输出的原因。 */
public enum FinishReason {
    /** 正常说完。 */
    END_TURN,
    /** 达到输出长度上限，回答被截断。 */
    MAX_TOKENS
}
