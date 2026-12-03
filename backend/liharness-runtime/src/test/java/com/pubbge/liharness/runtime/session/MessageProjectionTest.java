package com.pubbge.liharness.runtime.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.Role;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.tool.ToolResult;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MessageProjectionTest {

    private final List<SessionEntry> entries = new ArrayList<>();

    @Test
    void pairsToolCallsWithResults() {
        add(new SessionEvent.UserMessage("几点了"));
        add(assistant("", new ToolCall("c1", "get_time", "{}")));
        add(new SessionEvent.ToolCallFinished("c1", "get_time", ToolResult.ok("12:00"), Duration.ZERO));
        add(assistant("中午 12 点"));

        List<Message> messages = MessageProjection.project(entries);

        assertEquals(List.of(Role.USER, Role.ASSISTANT, Role.TOOL, Role.ASSISTANT), roles(messages));
        assertEquals("c1", messages.get(2).toolCallId());
    }

    @Test
    void closesToolCallsThatNeverRan() {
        add(new SessionEvent.UserMessage("做两件事"));
        add(assistant("", new ToolCall("c1", "a", "{}"), new ToolCall("c2", "b", "{}")));
        add(new SessionEvent.ToolCallFinished("c1", "a", ToolResult.ok("ok"), Duration.ZERO));
        add(new SessionEvent.UserMessage("继续"));

        List<Message> messages = MessageProjection.project(entries);

        assertEquals(List.of(Role.USER, Role.ASSISTANT, Role.TOOL, Role.TOOL, Role.USER), roles(messages));
        assertEquals("c2", messages.get(3).toolCallId());
        assertTrue(messages.get(3).error());
    }

    @Test
    void replacesCompactedPartWithSummary() {
        add(new SessionEvent.UserMessage("一"));
        add(assistant("答一"));
        long keep = add(new SessionEvent.UserMessage("二")).sequence();
        add(assistant("答二"));
        add(new SessionEvent.Compacted("聊过一", keep, "summary", 4, 2, 2));

        List<Message> messages = MessageProjection.project(entries);

        assertEquals(3, messages.size());
        assertEquals(MessageProjection.SUMMARY_PREFIX + "聊过一", messages.get(0).text());
        assertEquals("二", messages.get(1).text());
    }

    @Test
    void ignoresEverythingBeforeHistoryCleared() {
        add(new SessionEvent.UserMessage("旧的"));
        add(assistant("旧回答"));
        add(new SessionEvent.HistoryCleared());
        add(new SessionEvent.UserMessage("新的"));

        List<Message> messages = MessageProjection.project(entries);

        assertEquals(1, messages.size());
        assertEquals("新的", messages.get(0).text());
    }

    private SessionEntry add(SessionEvent event) {
        SessionEntry entry = new SessionEntry("s", entries.size() + 1L, Instant.EPOCH, null, event);
        entries.add(entry);
        return entry;
    }

    private static SessionEvent.AssistantMessage assistant(String text, ToolCall... calls) {
        return new SessionEvent.AssistantMessage(text, "", List.of(calls), TokenUsage.ZERO, "m");
    }

    private static List<Role> roles(List<Message> messages) {
        return messages.stream().map(Message::role).toList();
    }
}
