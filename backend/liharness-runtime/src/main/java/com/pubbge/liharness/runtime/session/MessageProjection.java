package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把会话日志投影成模型消息。
 *
 * <ul>
 *   <li>最后一次 {@link SessionEvent.HistoryCleared} 之前的内容全部忽略；</li>
 *   <li>最后一次 {@link SessionEvent.Compacted} 之后，被压缩的部分由一条摘要消息代替；</li>
 *   <li>助手消息中的每个工具调用后面都有对应的工具消息：没有结果的调用（回合中途结束）补一条"未执行"的错误结果；
 *       找不到对应调用的结果被丢弃。</li>
 * </ul>
 */
final class MessageProjection {

    static final String SUMMARY_PREFIX = "[对话摘要]\n";
    static final String NOT_EXECUTED = "未执行：回合在执行这个工具之前结束了";

    private MessageProjection() {
    }

    static List<Message> project(List<SessionEntry> entries) {
        int start = 0;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).event() instanceof SessionEvent.HistoryCleared) {
                start = i + 1;
                break;
            }
        }
        SessionEvent.Compacted compacted = null;
        for (int i = entries.size() - 1; i >= start; i--) {
            if (entries.get(i).event() instanceof SessionEvent.Compacted c) {
                compacted = c;
                break;
            }
        }

        List<Message> messages = new ArrayList<>();
        if (compacted != null) {
            messages.add(Message.user(SUMMARY_PREFIX + compacted.summary()));
        }
        Map<String, Boolean> pending = new LinkedHashMap<>();
        for (int i = start; i < entries.size(); i++) {
            SessionEntry entry = entries.get(i);
            if (compacted != null && entry.sequence() < compacted.keepFromSequence()) {
                continue;
            }
            SessionEvent event = entry.event();
            if (event instanceof SessionEvent.UserMessage user) {
                closePending(messages, pending);
                messages.add(Message.user(AttachmentText.render(user.text(), user.attachments()),
                    user.attachments().stream().filter(Attachment::viewableImage).toList()));
            } else if (event instanceof SessionEvent.AssistantMessage assistant) {
                closePending(messages, pending);
                if (assistant.text().isEmpty() && assistant.toolCalls().isEmpty()) {
                    continue;
                }
                messages.add(Message.assistant(assistant.text(), assistant.toolCalls()));
                for (ToolCall call : assistant.toolCalls()) {
                    pending.put(call.id(), Boolean.TRUE);
                }
            } else if (event instanceof SessionEvent.ToolCallFinished finished && pending.remove(finished.callId()) != null) {
                messages.add(Message.toolResult(finished.callId(), finished.result().output(), finished.result().error()));
            }
        }
        closePending(messages, pending);
        return messages;
    }

    private static void closePending(List<Message> messages, Map<String, Boolean> pending) {
        pending.keySet().forEach(callId -> messages.add(Message.toolResult(callId, NOT_EXECUTED, true)));
        pending.clear();
    }
}
