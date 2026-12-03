package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * 把会话日志投影成模型消息。
 *
 * <ul>
 *   <li>最后一次 {@link SessionEvent.HistoryCleared} 之前的内容全部忽略；</li>
 *   <li>用户消息和助手消息按顺序保留，空的助手消息（回合在模型输出之前结束）跳过。</li>
 * </ul>
 */
final class MessageProjection {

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
        List<Message> messages = new ArrayList<>();
        for (int i = start; i < entries.size(); i++) {
            SessionEvent event = entries.get(i).event();
            if (event instanceof SessionEvent.UserMessage user) {
                messages.add(Message.user(user.text()));
            } else if (event instanceof SessionEvent.AssistantMessage assistant && !assistant.text().isEmpty()) {
                messages.add(Message.assistant(assistant.text()));
            }
        }
        return messages;
    }
}
