package com.pubbge.liharness.llm;

/** 模型停止输出的原因。 */
public enum FinishReason {
    /** 正常说完。 */
    END_TURN,
    /** 要求调用工具，等待工具结果后继续。 */
    TOOL_USE,
    /** 达到输出长度上限，回答被截断。 */
    MAX_TOKENS
}
