package com.pubbge.liharness.session;

import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.tool.ToolResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 从会话日志中查询工具调用。把状态保存在调用历史里的工具（例如记忆、待办）用它重放出当前状态，
 * 这样状态随会话一起持久化，清空对话时也一起清空。
 */
public final class ToolCalls {

    private ToolCalls() {
    }

    /** 一次已完成的工具调用。 */
    public record Recorded(ToolCall call, ToolResult result) {
    }

    /** 最后一次清空对话之后，某个工具执行成功的调用，按发生顺序排列。 */
    public static List<Recorded> succeeded(Session session, String toolName) {
        List<SessionEntry> entries = session.entries();
        int start = 0;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).event() instanceof SessionEvent.HistoryCleared) {
                start = i + 1;
                break;
            }
        }
        Map<String, ToolCall> calls = new HashMap<>();
        List<Recorded> recorded = new ArrayList<>();
        for (SessionEntry entry : entries.subList(start, entries.size())) {
            if (entry.event() instanceof SessionEvent.AssistantMessage message) {
                message.toolCalls().stream().filter(c -> c.name().equals(toolName)).forEach(c -> calls.put(c.id(), c));
            } else if (entry.event() instanceof SessionEvent.ToolCallFinished finished
                    && !finished.result().error() && calls.containsKey(finished.callId())) {
                recorded.add(new Recorded(calls.remove(finished.callId()), finished.result()));
            }
        }
        return recorded;
    }
}
