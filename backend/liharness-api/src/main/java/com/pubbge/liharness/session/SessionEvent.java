package com.pubbge.liharness.session;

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

    record UserMessage(String text) implements SessionEvent {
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

    record ToolCallFinished(String callId, String toolName, ToolResult result, Duration duration)
            implements SessionEvent {
    }

    /** 回合结束。每个 {@link TurnStarted} 都恰好对应一个这条事件。 */
    record TurnFinished(String turnId, TurnOutcome outcome, String error, TokenUsage usage) implements SessionEvent {
    }

    /** 用户清空了对话。之前的内容不再发给模型，也不再显示。 */
    record HistoryCleared() implements SessionEvent {
    }

    record Renamed(String title) implements SessionEvent {
    }
}
