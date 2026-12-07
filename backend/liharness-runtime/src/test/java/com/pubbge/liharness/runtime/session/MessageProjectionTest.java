package com.pubbge.liharness.runtime.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.Role;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MessageProjectionTest {

    private final List<SessionEntry> entries = new ArrayList<>();

    @Test
    void pairsToolCallsWithResults() {
        add(new SessionEvent.UserMessage("几点了", List.of()));
        add(assistant("", new ToolCall("c1", "get_time", "{}")));
        add(new SessionEvent.ToolCallFinished("c1", "get_time", ToolResult.ok("12:00"), Duration.ZERO));
        add(assistant("中午 12 点"));

        List<Message> messages = MessageProjection.project(entries);

        assertEquals(List.of(Role.USER, Role.ASSISTANT, Role.TOOL, Role.ASSISTANT), roles(messages));
        assertEquals("c1", messages.get(2).toolCallId());
    }

    @Test
    void closesToolCallsThatNeverRan() {
        add(new SessionEvent.UserMessage("做两件事", List.of()));
        add(assistant("", new ToolCall("c1", "a", "{}"), new ToolCall("c2", "b", "{}")));
        add(new SessionEvent.ToolCallFinished("c1", "a", ToolResult.ok("ok"), Duration.ZERO));
        add(new SessionEvent.UserMessage("继续", List.of()));

        List<Message> messages = MessageProjection.project(entries);

        assertEquals(List.of(Role.USER, Role.ASSISTANT, Role.TOOL, Role.TOOL, Role.USER), roles(messages));
        assertEquals("c2", messages.get(3).toolCallId());
        assertTrue(messages.get(3).error());
    }

    @Test
    void inlinesTextAttachmentsAndKeepsImagesSeparate(@TempDir Path dir) throws IOException {
        Path note = Files.writeString(dir.resolve("note.txt"), "第一行\n第二行");
        Path picture = Files.write(dir.resolve("a.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G', 0});
        Path binary = Files.write(dir.resolve("data.bin"), new byte[] {1, 0, 2});
        add(new SessionEvent.UserMessage("看看这些", List.of(
            new Attachment("1", "note.txt", "text/plain", 16, note.toString()),
            new Attachment("2", "a.png", "image/png", 5, picture.toString()),
            new Attachment("3", "data.bin", null, 3, binary.toString()))));

        Message user = MessageProjection.project(entries).get(0);

        assertTrue(user.text().startsWith("看看这些"));
        assertTrue(user.text().contains("第一行\n第二行"), user.text());
        assertTrue(user.text().contains("二进制文件"), user.text());
        assertEquals(List.of("a.png"), user.images().stream().map(Attachment::name).toList());
    }

    @Test
    void replacesCompactedPartWithSummary() {
        add(new SessionEvent.UserMessage("一", List.of()));
        add(assistant("答一"));
        long keep = add(new SessionEvent.UserMessage("二", List.of())).sequence();
        add(assistant("答二"));
        add(new SessionEvent.Compacted("聊过一", keep, "summary", 4, 2, 2));

        List<Message> messages = MessageProjection.project(entries);

        assertEquals(3, messages.size());
        assertEquals(MessageProjection.SUMMARY_PREFIX + "聊过一", messages.get(0).text());
        assertEquals("二", messages.get(1).text());
    }

    @Test
    void ignoresEverythingBeforeHistoryCleared() {
        add(new SessionEvent.UserMessage("旧的", List.of()));
        add(assistant("旧回答"));
        add(new SessionEvent.HistoryCleared());
        add(new SessionEvent.UserMessage("新的", List.of()));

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
