package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.Tokens;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MockModelProviderTest {

    @Test
    void echoesLastUserMessageWithFinishedChunkAndUsage() {
        var provider = new MockModelProvider();
        assertTrue(provider.unavailableReason().isEmpty());
        var messages = List.of(Message.user("之前的问题"), Message.assistant("之前的回答", List.of()),
            Message.user("最新的问题"), Message.assistant("忽略这条助手消息", List.of()));
        var request = new ChatRequest("测试提示词", messages, List.of(), 8192);
        var chunks = new ArrayList<ChatChunk>();
        var response = provider.open("echo").stream(request, CancellationToken.NONE).collect(chunks::add);
        assertTrue(response.text().startsWith("（Mock 模型）已收到：最新的问题。"));
        assertEquals(FinishReason.END_TURN, response.finishReason());
        assertInstanceOf(ChatChunk.Finished.class, chunks.get(chunks.size() - 1));
        assertEquals(1, chunks.stream().filter(ChatChunk.Finished.class::isInstance).count());
        assertTrue(chunks.stream().filter(ChatChunk.TextDelta.class::isInstance)
            .map(ChatChunk.TextDelta.class::cast).allMatch(delta -> delta.text().length() <= 3));
        assertEquals(messages.stream().mapToLong(m -> Tokens.estimate(m.text())).sum()
            + Tokens.estimate(request.systemPrompt()), response.usage().input());
        assertEquals(Tokens.estimate(response.text()), response.usage().output());
    }

    @Test
    void handlesEmptyInputAndIdentityQuestion() {
        var model = new MockModelProvider().open("echo");
        assertEquals("（Mock 模型）请输入内容。",
            model.stream(new ChatRequest("", List.of(), List.of(), 8192), CancellationToken.NONE).collect(c -> {}).text());
        assertTrue(model.stream(new ChatRequest("", List.of(Message.user("你是谁")), List.of(), 8192), CancellationToken.NONE)
            .collect(c -> {}).text().contains("我是不联网的演示模型"));
        assertThrows(ConfigurationException.class, () -> new MockModelProvider().open("unknown"));
    }

    @Test
    void cancelledTokenStopsStream() {
        var cancel = new CancellationToken();
        try (var stream = new ScriptedStream(List.of(new ChatChunk.TextDelta("a"), new ChatChunk.TextDelta("b")), cancel, 0)) {
            assertEquals(new ChatChunk.TextDelta("a"), stream.next().orElseThrow());
            cancel.cancel();
            assertThrows(CancelledException.class, stream::next);
        }
    }

    @Test
    void interruptionCancelsStreamAndPreservesInterruptFlag() {
        try (var stream = new ScriptedStream(List.of(new ChatChunk.TextDelta("test")), CancellationToken.NONE, 15)) {
            Thread.currentThread().interrupt();
            try {
                assertThrows(CancelledException.class, stream::next);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        }
    }
}
