package com.pubbge.liharness.session;

/** 一个回合的结局。 */
public enum TurnOutcome {
    COMPLETED,
    CANCELLED,
    FAILED,
    /** 模型输出被截断。 */
    MAX_TOKENS
}
