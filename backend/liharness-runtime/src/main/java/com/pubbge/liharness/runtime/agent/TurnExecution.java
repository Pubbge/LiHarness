package com.pubbge.liharness.runtime.agent;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.guard.ContentGuard;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.Sessions;
import com.pubbge.liharness.session.TurnOutcome;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;

/**
 * 在一个会话里执行一个回合：追加回合开始与用户输入 → 检查输入 → 运行 Agent → 追加回合结束。
 * 顶层回合与委派出的子回合都走这里。
 *
 * <p>不抛异常：Agent 的任何结局都体现在返回值和 {@link SessionEvent.TurnFinished} 里。
 */
final class TurnExecution {

    private static final System.Logger LOG = System.getLogger(TurnExecution.class.getName());

    /** 一个回合的结果。text 是本回合最后一条助手消息，error 是非正常结束的说明。 */
    record Result(TurnOutcome outcome, String text, String error) {
    }

    final Sessions sessions;
    final Extensions<Agent> agents;
    final ExecutorService executor;
    final Path workspace;
    private final Extensions<ContentGuard> guards;

    TurnExecution(Sessions sessions, Extensions<Agent> agents, Extensions<ContentGuard> guards,
            ExecutorService executor, Path workspace) {
        this.sessions = sessions;
        this.agents = agents;
        this.guards = guards;
        this.executor = executor;
        this.workspace = workspace;
    }

    /**
     * @param attachments 随输入上传的文件
     * @param checkInput 是否让 {@link ContentGuard} 检查输入。委派给子 Agent 的输入来自模型，不检查
     */
    Result execute(Session session, Agent agent, String turnId, String input, List<Attachment> attachments,
            CancellationToken cancel, boolean checkInput) {
        long start = session.append(new SessionEvent.TurnStarted(turnId, agent.name()), agent.name()).sequence();
        session.append(new SessionEvent.UserMessage(input, attachments), null);

        TurnOutcome outcome = TurnOutcome.COMPLETED;
        String error = null;
        Optional<String> blocked = checkInput ? blockedReason(input) : Optional.empty();
        if (blocked.isPresent()) {
            session.append(new SessionEvent.GuardBlocked(SessionEvent.GuardBlocked.Stage.INPUT, "用户输入", blocked.get()), null);
            outcome = TurnOutcome.BLOCKED;
            error = blocked.get();
        } else {
            SessionAgentRun run = new SessionAgentRun(this, turnId, agent.name(), session, input, cancel);
            try {
                cancel.throwIfCancelled();
                agent.run(run);
                outcome = run.outcome();
                error = run.reason();
            } catch (CancelledException e) {
                outcome = TurnOutcome.CANCELLED;
                error = "已停止";
            } catch (RuntimeException e) {
                outcome = TurnOutcome.FAILED;
                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                LOG.log(Level.DEBUG, "回合 " + turnId + " 失败", e);
            }
        }

        TokenUsage usage = TokenUsage.ZERO;
        String text = "";
        for (SessionEntry entry : session.entries()) {
            if (entry.sequence() > start && entry.event() instanceof SessionEvent.AssistantMessage message) {
                usage = message.usage() == null ? usage : usage.plus(message.usage());
                text = message.text();
            }
        }
        session.append(new SessionEvent.TurnFinished(turnId, outcome, error, usage), agent.name());
        return new Result(outcome, text, error);
    }

    private Optional<String> blockedReason(String input) {
        for (ContentGuard guard : guards.all()) {
            Optional<String> reason = guard.checkInput(input);
            if (reason.isPresent()) {
                return reason;
            }
        }
        return Optional.empty();
    }
}
