package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatResponse;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.llm.Tokens;
import com.pubbge.liharness.session.ContextUsage;
import com.pubbge.liharness.session.LiveUpdate;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import java.util.List;

/**
 * 通用的对话 Agent：把会话日志投影成消息，调用当前模型，把回答追加进会话。
 *
 * <p>无状态：每次都从会话日志投影出消息，同一实例可以同时服务多个会话。调用模型前记录上下文构成。
 */
final class AgentLoop implements Agent {

    private final ModelCatalog models;

    AgentLoop(ModelCatalog models) {
        this.models = models;
    }

    @Override
    public String name() {
        return "default";
    }

    @Override
    public String description() {
        return "通用助手：对话";
    }

    @Override
    public void run(AgentRun run) {
        Session session = run.session();
        ResolvedModel model = models.resolve(models.defaultModel());
        run.cancel().throwIfCancelled();
        List<Message> messages = session.messages();
        ChatRequest request = new ChatRequest("", messages, model.info().maxOutputTokens());
        session.append(new SessionEvent.ModelCalled(1, model.id().toString(), measure("", messages)), name());
        ChatResponse response = model.model().stream(request, run.cancel()).collect(chunk -> forward(session, chunk));
        session.append(new SessionEvent.AssistantMessage(response.text(), response.reasoning(), List.of(),
            response.usage(), model.id().toString()), name());
        if (response.finishReason() == FinishReason.MAX_TOKENS) {
            run.endWith(TurnOutcome.MAX_TOKENS, "回答达到输出长度上限被截断了，可以回复“继续”让它接着写。");
        }
    }

    private static void forward(Session session, ChatChunk chunk) {
        if (chunk instanceof ChatChunk.TextDelta delta) {
            session.publish(new LiveUpdate.TextDelta(delta.text()));
        } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
            session.publish(new LiveUpdate.ReasoningDelta(delta.text()));
        }
    }

    /** 按来源拆分这次调用的上下文。 */
    static ContextUsage measure(String system, List<Message> messages) {
        int users = 0;
        int assistants = 0;
        long userTokens = 0;
        long assistantTokens = 0;
        for (Message message : messages) {
            switch (message.role()) {
                case USER -> {
                    users++;
                    userTokens += Tokens.estimate(message.text());
                }
                case ASSISTANT -> {
                    assistants++;
                    assistantTokens += Tokens.estimate(message.text());
                }
            }
        }
        return new ContextUsage(new ContextUsage.Part(system.isEmpty() ? 0 : 1, Tokens.estimate(system)),
            ContextUsage.Part.EMPTY, new ContextUsage.Part(users, userTokens),
            new ContextUsage.Part(assistants, assistantTokens), ContextUsage.Part.EMPTY);
    }
}
