package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentProfile;
import com.pubbge.liharness.agent.AgentResult;
import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.guard.ContentGuard;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatResponse;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.llm.Tokens;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;
import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.SystemPromptAssembler;
import com.pubbge.liharness.session.ContextUsage;
import com.pubbge.liharness.session.LiveUpdate;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolInvoker;
import com.pubbge.liharness.tool.ToolResult;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 按一份 {@link AgentProfile} 运行的 Agent：调用模型 → 执行它要求的工具 → 把结果追加进会话 → 再调用模型，
 * 直到模型不再要求调用工具、达到最大步数或被取消。
 *
 * <p>无状态：每一步都从会话日志投影出消息，同一实例可以同时服务多个会话。
 * 每次调用模型前记录上下文构成，最终回答在写入会话前经过输出守卫。
 */
final class AgentLoop implements Agent {

    static final String OUTPUT_REPLACED = "（输出守卫）该回答命中了敏感规则，已被替换。";

    private final AgentProfile profile;
    private final ModelCatalog models;
    private final ToolInvoker tools;
    private final SystemPromptAssembler prompts;
    private final Extensions<ContentGuard> guards;

    AgentLoop(AgentProfile profile, ModelCatalog models, ToolInvoker tools, SystemPromptAssembler prompts,
            Extensions<ContentGuard> guards) {
        this.profile = profile;
        this.models = models;
        this.tools = tools;
        this.prompts = prompts;
        this.guards = guards;
    }

    @Override
    public String name() {
        return profile.name();
    }

    @Override
    public String description() {
        return profile.description();
    }

    @Override
    public void run(AgentRun run) {
        Session session = run.session();
        ResolvedModel model = models.resolve(profile.model() == null ? models.defaultModel() : profile.model());
        for (int step = 1; step <= profile.maxSteps(); step++) {
            run.cancel().throwIfCancelled();
            String system = prompts.assemble(new PromptContext(name(), profile.instructions(), run.workspace(), session,
                run.input()));
            List<ToolSpec> specs = tools.specs(profile.tools());
            List<Message> messages = session.messages();
            ChatRequest request = new ChatRequest(system, messages, specs, model.info().maxOutputTokens());
            session.append(new SessionEvent.ModelCalled(step, model.id().toString(), measure(system, specs, messages)), name());

            ChatResponse response = model.model().stream(request, run.cancel()).collect(chunk -> forward(session, chunk));
            String text = response.hasToolCalls() ? response.text() : checkOutput(session, response.text());
            session.append(new SessionEvent.AssistantMessage(text, response.reasoning(), response.toolCalls(),
                response.usage(), model.id().toString()), name());

            if (!response.hasToolCalls()) {
                if (response.finishReason() == FinishReason.MAX_TOKENS) {
                    run.endWith(TurnOutcome.MAX_TOKENS, "回答达到输出长度上限被截断了，可以回复“继续”让它接着写。");
                }
                return;
            }
            for (ToolCall call : response.toolCalls()) {
                runTool(run, call);
            }
        }
        run.endWith(TurnOutcome.MAX_STEPS,
            "已达到单回合最大步数 " + profile.maxSteps() + "，回合被中止。可以回复“继续”让它接着做。");
    }

    private void runTool(AgentRun run, ToolCall call) {
        Session session = run.session();
        session.publish(new LiveUpdate.ToolCallStarted(call.id(), call.name(), call.arguments()));
        long start = System.nanoTime();
        ToolResult result = tools.invoke(call, profile.tools(), new LoopToolContext(run, call.id()));
        session.append(new SessionEvent.ToolCallFinished(call.id(), call.name(), result,
            Duration.ofNanos(System.nanoTime() - start)), name());
    }

    private String checkOutput(Session session, String text) {
        for (ContentGuard guard : guards.all()) {
            Optional<String> reason = guard.checkOutput(text);
            if (reason.isPresent()) {
                session.append(new SessionEvent.GuardBlocked(SessionEvent.GuardBlocked.Stage.OUTPUT, "模型回答",
                    reason.get()), name());
                return OUTPUT_REPLACED;
            }
        }
        return text;
    }

    private static void forward(Session session, ChatChunk chunk) {
        if (chunk instanceof ChatChunk.TextDelta delta) {
            session.publish(new LiveUpdate.TextDelta(delta.text()));
        } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
            session.publish(new LiveUpdate.ReasoningDelta(delta.text()));
        }
    }

    /** 按来源拆分这次调用的上下文。 */
    static ContextUsage measure(String system, List<ToolSpec> specs, List<Message> messages) {
        long toolTokens = specs.stream()
            .mapToLong(s -> Tokens.estimate(s.name()) + Tokens.estimate(s.description()) + Tokens.estimate(s.parameters()))
            .sum();
        int users = 0;
        int assistants = 0;
        int results = 0;
        long userTokens = 0;
        long assistantTokens = 0;
        long resultTokens = 0;
        for (Message message : messages) {
            switch (message.role()) {
                case USER -> {
                    users++;
                    userTokens += Tokens.estimate(message.text());
                }
                case ASSISTANT -> {
                    assistants++;
                    assistantTokens += Tokens.estimate(message.text());
                    for (ToolCall call : message.toolCalls()) {
                        assistantTokens += Tokens.estimate(call.name()) + Tokens.estimate(call.arguments());
                    }
                }
                case TOOL -> {
                    results++;
                    resultTokens += Tokens.estimate(message.text());
                }
            }
        }
        return new ContextUsage(new ContextUsage.Part(system.isEmpty() ? 0 : 1, Tokens.estimate(system)),
            new ContextUsage.Part(specs.size(), toolTokens), new ContextUsage.Part(users, userTokens),
            new ContextUsage.Part(assistants, assistantTokens), new ContextUsage.Part(results, resultTokens));
    }

    /** 交给工具的运行环境：进度推给界面，委派交给本次运行。 */
    private record LoopToolContext(AgentRun run, String callId) implements ToolContext {

        @Override
        public Session session() {
            return run.session();
        }

        @Override
        public String turnId() {
            return run.turnId();
        }

        @Override
        public Path workspace() {
            return run.workspace();
        }

        @Override
        public CancellationToken cancel() {
            return run.cancel();
        }

        @Override
        public void progress(String message) {
            run.session().publish(new LiveUpdate.ToolProgress(callId, message));
        }

        @Override
        public AgentResult delegate(String agent, String input) {
            return run.delegate(agent, input);
        }
    }
}
