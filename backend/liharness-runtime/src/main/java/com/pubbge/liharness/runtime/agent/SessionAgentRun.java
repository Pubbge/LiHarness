package com.pubbge.liharness.runtime.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentException;
import com.pubbge.liharness.agent.AgentResult;
import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.agent.Delegation;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/** 绑定到一个会话的 {@link AgentRun}。委派时为子 Agent 创建子会话和子取消令牌，在当前线程同步执行。 */
final class SessionAgentRun implements AgentRun {

    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

    private final TurnExecution execution;
    private final String turnId;
    private final String agent;
    private final Session session;
    private final String input;
    private final CancellationToken cancel;
    private TurnOutcome outcome = TurnOutcome.COMPLETED;
    private String reason;

    SessionAgentRun(TurnExecution execution, String turnId, String agent, Session session, String input,
            CancellationToken cancel) {
        this.execution = execution;
        this.turnId = turnId;
        this.agent = agent;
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
    public AgentResult delegate(String agentName, String task) {
        Agent target = execution.agents.find(agentName)
            .orElseThrow(() -> new IllegalArgumentException("没有名为 " + agentName + " 的 Agent"));
        cancel.throwIfCancelled();
        Session child = execution.sessions.createChild(session.info().id());
        session.append(new SessionEvent.DelegationStarted(child.info().id(), agentName, task), agent);
        TurnExecution.Result result = execution.execute(child, target, UUID.randomUUID().toString(), task, List.of(),
            cancel.child(), false);
        session.append(new SessionEvent.DelegationFinished(child.info().id(), result.outcome()), agent);
        cancel.throwIfCancelled();
        return new AgentResult(child.info().id(), result.outcome(), result.text(), result.error());
    }

    @Override
    public <T> T delegate(String agentName, String task, Class<T> outputType) {
        String request = task + "\n\n只输出一个 JSON 对象，不要输出其他任何文字。字段：" + describe(outputType);
        AgentResult result = delegate(agentName, request);
        for (int attempt = 0; attempt < 2; attempt++) {
            if (!result.succeeded()) {
                throw new AgentException(agentName + " 没有完成：" + result.error(), result);
            }
            try {
                return MAPPER.readValue(stripFence(result.text()), outputType);
            } catch (JsonProcessingException e) {
                if (attempt == 1) {
                    throw new AgentException(agentName + " 的输出无法解析为 " + outputType.getSimpleName(), result);
                }
                result = delegate(agentName, request + "\n\n上一次的输出无法解析（" + e.getOriginalMessage()
                    + "），请只输出 JSON 对象。");
            }
        }
        throw new IllegalStateException("不可达");
    }

    @Override
    public List<AgentResult> parallel(List<Delegation> delegations) {
        List<CompletableFuture<AgentResult>> futures = new ArrayList<>(delegations.size());
        for (Delegation delegation : delegations) {
            futures.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return delegate(delegation.agent(), delegation.input());
                } catch (IllegalArgumentException e) {
                    return new AgentResult(null, TurnOutcome.FAILED, "", e.getMessage());
                }
            }, execution.executor));
        }
        List<AgentResult> results = futures.stream().map(CompletableFuture::join).toList();
        cancel.throwIfCancelled();
        return results;
    }

    @Override
    public void reply(String text) {
        session.append(new SessionEvent.AssistantMessage(text, "", List.of(), TokenUsage.ZERO, null), agent);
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

    private static String describe(Class<?> type) {
        if (!type.isRecord()) {
            return type.getSimpleName();
        }
        return Arrays.stream(type.getRecordComponents())
            .map(c -> c.getName() + "(" + c.getType().getSimpleName() + ")")
            .collect(Collectors.joining("、"));
    }

    private static String stripFence(String text) {
        String trimmed = text.strip();
        if (trimmed.startsWith("```")) {
            int firstLine = trimmed.indexOf('\n');
            int closing = trimmed.lastIndexOf("```");
            if (firstLine > 0 && closing > firstLine) {
                return trimmed.substring(firstLine + 1, closing).strip();
            }
        }
        return trimmed;
    }
}
