package com.pubbge.liharness.agent;

import com.pubbge.liharness.session.TurnOutcome;

/**
 * 一次委派的结果。
 *
 * @param sessionId 子会话 id，可据此查看完整过程
 * @param text      子 Agent 的最终回答
 * @param error     失败原因；成功时为 null
 */
public record AgentResult(String sessionId, TurnOutcome outcome, String text, String error) {

    public boolean succeeded() {
        return outcome == TurnOutcome.COMPLETED;
    }
}
