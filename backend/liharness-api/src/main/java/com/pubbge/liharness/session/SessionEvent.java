package com.pubbge.liharness.session;

import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.tool.ToolResult;
import java.time.Duration;
import java.util.List;

/**
 * 会话日志中的一条事件。会话日志只追加、不修改，是会话状态的唯一来源：
 * 发给模型的消息、界面上的对话与执行时序、持久化文件都由它推导出来。
 *
 * <p>新增事件类型时，要同时决定它如何投影成模型消息（见 {@link Session#messages()}）。
 */
public sealed interface SessionEvent {

    record TurnStarted(String turnId, String agent) implements SessionEvent {
    }

    /**
     * 用户的输入。
     *
     * @param attachments 随消息上传的文件；旧版本写下的会话日志里没有这个字段，读出来是空列表
     */
    record UserMessage(String text, List<Attachment> attachments) implements SessionEvent {

        public UserMessage {
            text = text == null ? "" : text;
            attachments = attachments == null ? List.of() : List.copyOf(attachments);
        }
    }

    /** 输入命中了某个技能的触发词，技能全文会注入本回合的系统提示词。 */
    record SkillActivated(String name, int characters) implements SessionEvent {
    }

    /** 即将调用模型。记录本次调用的上下文构成，供观测使用。 */
    record ModelCalled(int step, String model, ContextUsage context) implements SessionEvent {
    }

    /** 模型的一次回复。 */
    record AssistantMessage(String text, String reasoning, List<ToolCall> toolCalls, TokenUsage usage, String model)
            implements SessionEvent {

        public AssistantMessage {
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        }
    }

    /** 守卫拦下了输入、工具调用或输出。 */
    record GuardBlocked(Stage stage, String subject, String reason) implements SessionEvent {

        public enum Stage {
            INPUT,
            TOOL,
            OUTPUT
        }
    }

    /** 工具调用需要用户批准，回合暂停等待决定。 */
    record ApprovalRequested(String requestId, String callId, String toolName, String arguments, String reason,
            int timeoutSeconds) implements SessionEvent {
    }

    /**
     * 用户对审批请求的决定。
     *
     * @param note 补充说明，例如"等待超时"、"本对话已信任全部工具"
     */
    record ApprovalResolved(String requestId, boolean approved, String note) implements SessionEvent {
    }

    record ToolCallFinished(String callId, String toolName, ToolResult result, Duration duration)
            implements SessionEvent {
    }

    /** 本会话把一项任务委派给另一个 Agent，过程记录在子会话中。 */
    record DelegationStarted(String childSessionId, String agent, String input) implements SessionEvent {
    }

    record DelegationFinished(String childSessionId, TurnOutcome outcome) implements SessionEvent {
    }

    /** 回合结束。每个 {@link TurnStarted} 都恰好对应一个这条事件。 */
    record TurnFinished(String turnId, TurnOutcome outcome, String error, TokenUsage usage) implements SessionEvent {
    }

    /**
     * 历史被压缩：序号小于 keepFromSequence 的内容由 summary 代替，之后的原样保留。
     *
     * @param mode           {@code summary} 由模型生成摘要；{@code sliding} 摘要失败，直接丢弃旧内容
     * @param messagesBefore 压缩前的消息数
     * @param compacted      被压缩的消息数
     * @param kept           原样保留的消息数
     */
    record Compacted(String summary, long keepFromSequence, String mode, int messagesBefore, int compacted, int kept)
            implements SessionEvent {
    }

    /** 用户清空了对话。之前的内容不再发给模型，也不再显示。 */
    record HistoryCleared() implements SessionEvent {
    }

    record Renamed(String title) implements SessionEvent {
    }
}
