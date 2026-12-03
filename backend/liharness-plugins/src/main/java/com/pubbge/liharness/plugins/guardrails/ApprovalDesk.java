package com.pubbge.liharness.plugins.guardrails;

import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.kernel.Registration;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.tool.ToolApprovals;
import com.pubbge.liharness.tool.ToolContext;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 人工审批。工具线程发起请求后阻塞等待，界面上的审批卡片把用户的决定送回来。
 * 超时视为拒绝；回合被取消时立即结束等待。插件停用时，所有等待中的请求按拒绝处理。
 */
final class ApprovalDesk implements ToolApprovals {

    private final int timeoutSeconds;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Set<String> trusted = ConcurrentHashMap.newKeySet();

    ApprovalDesk(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public boolean request(ToolContext context, String toolName, String arguments, String reason) {
        Session session = context.session();
        if (trusted.contains(session.info().id())) {
            return true;
        }
        String requestId = "ap-" + UUID.randomUUID().toString().substring(0, 8);
        Pending request = new Pending(session.info().id(), new CompletableFuture<>());
        pending.put(requestId, request);
        session.append(new SessionEvent.ApprovalRequested(requestId, context.callId(), toolName, arguments, reason,
            timeoutSeconds), null);
        Registration hook = context.cancel().onCancel(() -> request.decision.complete(Decision.CANCELLED));
        Decision decision;
        try {
            decision = request.decision.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            decision = Decision.TIMED_OUT;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            decision = Decision.CANCELLED;
        } catch (ExecutionException e) {
            decision = Decision.REJECTED;
        } finally {
            hook.close();
            pending.remove(requestId);
        }
        session.append(new SessionEvent.ApprovalResolved(requestId, decision.approved, decision.note), null);
        if (decision == Decision.CANCELLED) {
            throw new CancelledException();
        }
        return decision.approved;
    }

    @Override
    public boolean resolve(String requestId, boolean approved, boolean trustSession) {
        Pending request = pending.get(requestId);
        if (request == null) {
            return false;
        }
        if (approved && trustSession) {
            trusted.add(request.sessionId);
        }
        return request.decision.complete(approved ? (trustSession ? Decision.TRUSTED : Decision.APPROVED) : Decision.REJECTED);
    }

    @Override
    public void revokeTrust(String sessionId) {
        trusted.remove(sessionId);
    }

    boolean isTrusted(String sessionId) {
        return trusted.contains(sessionId);
    }

    /** 插件停用时调用：等待中的请求一律拒绝，工具线程不会一直挂着。 */
    void rejectAll() {
        pending.values().forEach(p -> p.decision.complete(Decision.REJECTED));
    }

    private record Pending(String sessionId, CompletableFuture<Decision> decision) {
    }

    private enum Decision {
        APPROVED(true, "已批准"),
        TRUSTED(true, "已批准，并信任本对话之后的全部工具调用"),
        REJECTED(false, "已拒绝"),
        TIMED_OUT(false, "等待超时，视为拒绝"),
        CANCELLED(false, "回合已停止");

        final boolean approved;
        final String note;

        Decision(boolean approved, String note) {
            this.approved = approved;
            this.note = note;
        }
    }
}
