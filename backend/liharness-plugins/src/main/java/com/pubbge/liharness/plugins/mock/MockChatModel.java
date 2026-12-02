package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatStream;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.Role;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.Tokens;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 不联网的演示模型：把用户最后一句话复述回去，并以流式片段逐段返回。
 * 协议是真的，智能是演的，用来在没有 API Key 时观察完整的调用过程。
 */
final class MockChatModel implements ChatModel {

    private static final long CHUNK_DELAY_MILLIS = 15;

    @Override
    public ChatStream stream(ChatRequest request, CancellationToken cancel) {
        String input = lastUserMessage(request.messages());
        String answer = chat(input);
        long promptTokens = request.messages().stream().mapToLong(m -> Tokens.estimate(m.text())).sum()
            + Tokens.estimate(request.systemPrompt());
        List<ChatChunk> chunks = new ArrayList<>();
        for (int i = 0; i < answer.length(); i += 3) {
            chunks.add(new ChatChunk.TextDelta(answer.substring(i, Math.min(answer.length(), i + 3))));
        }
        chunks.add(new ChatChunk.Finished(FinishReason.END_TURN, new TokenUsage(promptTokens, Tokens.estimate(answer))));
        return new ScriptedStream(chunks, cancel, CHUNK_DELAY_MILLIS);
    }

    private static String chat(String input) {
        if (input.isBlank()) {
            return "（Mock 模型）请输入内容。";
        }
        if (input.contains("你是谁")) {
            return "（Mock 模型）我是不联网的演示模型：协议是真的，智能是演的。设置好 API Key 后即可换成真实模型。";
        }
        return "（Mock 模型）已收到：" + abbreviate(input, 60) + "。当前是演示模式（现在是 "
            + LocalTime.now().truncatedTo(ChronoUnit.MINUTES) + "）。";
    }

    private static String lastUserMessage(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role() == Role.USER) {
                return messages.get(i).text();
            }
        }
        return "";
    }

    private static String abbreviate(String text, int length) {
        String line = text.strip();
        return line.length() > length ? line.substring(0, length) + "…" : line;
    }
}
