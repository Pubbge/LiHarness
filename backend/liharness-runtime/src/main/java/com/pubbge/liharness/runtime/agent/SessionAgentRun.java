package com.pubbge.liharness.runtime.agent;

import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.TurnOutcome;
import java.nio.file.Path;

/** 绑定到一个会话的 {@link AgentRun}。 */
final class SessionAgentRun implements AgentRun {

    private final TurnExecution execution;
    private final String turnId;
    private final Session session;
    private final String input;
    private final CancellationToken cancel;
    private TurnOutcome outcome = TurnOutcome.COMPLETED;
    private String reason;

    SessionAgentRun(TurnExecution execution, String turnId, Session session, String input, CancellationToken cancel) {
        this.execution = execution;
        this.turnId = turnId;
        this.session = session;
        this.input = input;
        this.cancel = cancel;
    }

    @Override
    public String turnId() {
        return turnId;
    }

    @Override
    public Session session() {
        return session;
    }

    @Override
    public String input() {
        return input;
    }

    @Override
    public Path workspace() {
        return execution.workspace;
    }

    @Override
    public CancellationToken cancel() {
        return cancel;
    }

    @Override
    public void endWith(TurnOutcome outcome, String reason) {
        this.outcome = outcome;
        this.reason = reason;
    }

    TurnOutcome outcome() {
        return outcome;
    }

    String reason() {
        return reason;
    }
}
