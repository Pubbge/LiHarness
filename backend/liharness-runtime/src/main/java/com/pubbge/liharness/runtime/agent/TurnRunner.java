package com.pubbge.liharness.runtime.agent;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.guard.ContentGuard;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.Sessions;
import com.pubbge.liharness.session.TurnOutcome;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 启动和取消回合。一个会话同一时刻只允许一个回合，回合在 executor 上异步执行。
 *
 * <p>回合的过程全部以事件形式写入会话，调用方订阅会话事件即可看到进展。
 */
public final class TurnRunner implements AutoCloseable {

    private final Sessions sessions;
    private final Extensions<Agent> agents;
    private final ExecutorService executor;
    private final TurnExecution execution;
    private final Map<String, RunningTurn> byTurn = new ConcurrentHashMap<>();
    private final Map<String, RunningTurn> bySession = new ConcurrentHashMap<>();

    public TurnRunner(Sessions sessions, Extensions<Agent> agents, Extensions<ContentGuard> guards,
            ExecutorService executor, Path workspace) {
        this.sessions = sessions;
        this.agents = agents;
        this.executor = executor;
        this.execution = new TurnExecution(sessions, agents, guards, executor, workspace);
    }

    /**
     * @throws IllegalArgumentException 会话或 Agent 不存在
     * @throws ConfigurationException   Agent 依赖的其他 Agent 不存在，消息会列出缺少的名字
     * @throws IllegalStateException    该会话已有进行中的回合
     */
    public RunningTurn start(String sessionId, String agentName, String input) {
        return start(sessionId, agentName, input, List.of());
    }

    /**
     * 发起回合，输入附带上传的文件。
     *
     * @throws IllegalArgumentException 会话或 Agent 不存在
     * @throws ConfigurationException   Agent 依赖的其他 Agent 不存在，消息会列出缺少的名字
     * @throws IllegalStateException    该会话已有进行中的回合
     */
    public RunningTurn start(String sessionId, String agentName, String input, List<Attachment> attachments) {
        Session session = sessions.find(sessionId)
            .orElseThrow(() -> new IllegalArgumentException("没有 id 为 " + sessionId + " 的会话"));
        Agent agent = agents.find(agentName)
            .orElseThrow(() -> new IllegalArgumentException("没有名为 " + agentName + " 的 Agent"));
        List<String> missing = missingDependencies(agent);
        if (!missing.isEmpty()) {
            throw new ConfigurationException(agentName + " 无法运行：缺少 " + String.join("、", missing));
        }
        RunningTurn turn = new RunningTurn(UUID.randomUUID().toString(), sessionId, agentName,
            new CancellationToken(), new CompletableFuture<>());
        if (bySession.putIfAbsent(sessionId, turn) != null) {
            throw new IllegalStateException("这个会话正在回答上一个问题");
        }
        byTurn.put(turn.turnId(), turn);
        try {
            executor.execute(() -> run(session, agent, turn, input, attachments));
        } catch (RuntimeException e) {
            release(turn);
            throw e;
        }
        return turn;
    }

    /** 请求取消；回合会尽快以 CANCELLED 结束。回合不存在或已结束时返回 false。 */
    public boolean cancel(String turnId) {
        RunningTurn turn = byTurn.get(turnId);
        if (turn == null) {
            return false;
        }
        turn.cancel().cancel();
        return true;
    }

    public Optional<RunningTurn> find(String turnId) {
        return Optional.ofNullable(byTurn.get(turnId));
    }

    /** 会话中正在进行的回合。 */
    public Optional<RunningTurn> activeIn(String sessionId) {
        return Optional.ofNullable(bySession.get(sessionId));
    }

    /** Agent 声明依赖、但当前不存在的其他 Agent。 */
    public List<String> missingDependencies(Agent agent) {
        return agent.dependsOn().stream().filter(name -> agents.find(name).isEmpty()).sorted().toList();
    }

    /** 取消全部进行中的回合，最多等待 5 秒让它们结束。 */
    @Override
    public void close() {
        byTurn.values().forEach(turn -> turn.cancel().cancel());
        executor.shutdown();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run(Session session, Agent agent, RunningTurn turn, String input, List<Attachment> attachments) {
        TurnOutcome outcome = TurnOutcome.FAILED;
        try {
            outcome = execution.execute(session, agent, turn.turnId(), input, attachments, turn.cancel(), true).outcome();
        } finally {
            release(turn);
            turn.outcome().complete(outcome);
        }
    }

    private void release(RunningTurn turn) {
        byTurn.remove(turn.turnId());
        bySession.remove(turn.sessionId(), turn);
    }
}
