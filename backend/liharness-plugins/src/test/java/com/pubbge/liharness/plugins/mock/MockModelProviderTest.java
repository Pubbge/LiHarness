package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatException;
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
        var messages = List.of(Message.user("之前的问题"), Message.assistant("之前的回答"),
            Message.user("最新的问题"), Message.assistant("忽略这条助手消息"));
        var request = new ChatRequest("测试提示词", messages, 8192);
        var chunks = new ArrayList<ChatChunk>();
        var response = provider.open("echo").stream(request).collect(chunks::add);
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
            model.stream(new ChatRequest("", List.of(), 8192)).collect(c -> {}).text());
        assertTrue(model.stream(new ChatRequest("", List.of(Message.user("你是谁")), 8192))
            .collect(c -> {}).text().contains("我是不联网的演示模型"));
        assertThrows(ConfigurationException.class, () -> new MockModelProvider().open("unknown"));
    }

    @Test
    void interruptionFailsStreamAndPreservesInterruptFlag() {
        try (var stream = new ScriptedStream(List.of(new ChatChunk.TextDelta("test")), 15)) {
            Thread.currentThread().interrupt();
            try {
                assertThrows(ChatException.class, stream::next);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
            }
        }
    }
}
