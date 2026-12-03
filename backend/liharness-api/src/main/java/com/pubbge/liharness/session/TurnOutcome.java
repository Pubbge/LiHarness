package com.pubbge.liharness.session;

/** 一个回合的结局。 */
public enum TurnOutcome {
    COMPLETED,
    CANCELLED,
    FAILED,
    /** 输入被守卫拦下，没有调用模型。 */
    BLOCKED,
    /** 达到单回合最大步数被中止。 */
    MAX_STEPS,
    /** 模型输出被截断。 */
    MAX_TOKENS
}
