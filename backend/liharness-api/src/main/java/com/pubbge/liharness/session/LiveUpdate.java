package com.pubbge.liharness.session;

/** 回合进行中的实时进度，只推送给在线订阅者，不写入会话日志。完整内容最终会以 {@link SessionEvent} 落盘。 */
public sealed interface LiveUpdate {

    record TextDelta(String text) implements LiveUpdate {
    }

    record ReasoningDelta(String text) implements LiveUpdate {
    }

    record ToolCallStarted(String callId, String toolName, String arguments) implements LiveUpdate {
    }

    record ToolProgress(String callId, String message) implements LiveUpdate {
    }
}
