package com.pubbge.liharness.runtime.agent;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.TurnOutcome;
import java.util.concurrent.CompletableFuture;

/**
 * 正在进行的回合。
 *
 * @param outcome 回合结束时完成，不会异常完成
 */
public record RunningTurn(String turnId, String sessionId, String agent, CancellationToken cancel,
        CompletableFuture<TurnOutcome> outcome) {
}
