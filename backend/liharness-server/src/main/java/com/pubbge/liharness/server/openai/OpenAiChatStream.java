package com.pubbge.liharness.server.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.server.llm.ChatChunk;
import com.pubbge.liharness.server.llm.ChatException;
import com.pubbge.liharness.server.llm.ChatStream;
import com.pubbge.liharness.server.llm.FinishReason;
import com.pubbge.liharness.server.llm.TokenUsage;
import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * 把 SSE 响应体解析成 {@link ChatChunk}。一个 SSE 事件可能产生多个片段，多出来的先缓存，下次 {@link #next()} 再返回。
 *
 * <p>结束标记 {@link ChatChunk.Finished} 在收到 {@code [DONE]} 或流结束时发出：用量通常在最后一个事件里单独到达，
 * 所以不能一看到 finish_reason 就结束。
 */
final class OpenAiChatStream implements ChatStream {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final BufferedReader body;
    private final Deque<ChatChunk> pending = new ArrayDeque<>();
    private String finishReason;
    private TokenUsage usage = TokenUsage.ZERO;
    private boolean finished;

    OpenAiChatStream(BufferedReader body) {
        this.body = body;
    }

    @Override
    public Optional<ChatChunk> next() {
        while (pending.isEmpty() && !finished) {
            String line = readLine();
            if (line == null) {
                finish();
            } else if (line.startsWith("data:")) {
                String data = line.substring(5).strip();
                if (data.equals("[DONE]")) {
                    finish();
                } else if (!data.isEmpty()) {
                    parse(data);
                }
            }
        }
        return Optional.ofNullable(pending.poll());
    }

    @Override
    public void close() {
        try {
            body.close();
        } catch (IOException e) {
            // 关闭失败不影响结果：连接要么已经断开，要么会被垃圾回收
        }
    }

    private String readLine() {
        try {
            return body.readLine();
        } catch (IOException e) {
            throw new ChatException("读取模型输出时连接中断：" + e.getMessage(), e);
        }
    }

    private void parse(String data) {
        JsonNode event;
        try {
            event = MAPPER.readTree(data);
        } catch (JsonProcessingException e) {
            throw new ChatException("模型返回了无法解析的数据：" + abbreviate(data), e);
        }
        if (event.has("error")) {
            throw new ChatException("模型服务报错：" + event.get("error").path("message").asText(event.get("error").toString()));
        }
        JsonNode usageNode = event.get("usage");
        if (usageNode != null && usageNode.isObject()) {
            usage = new TokenUsage(usageNode.path("prompt_tokens").asLong(), usageNode.path("completion_tokens").asLong());
        }
        JsonNode choice = event.path("choices").path(0);
        if (choice.isMissingNode()) {
            return;
        }
        JsonNode delta = choice.path("delta");
        text(delta, "reasoning_content").ifPresent(t -> pending.add(new ChatChunk.ReasoningDelta(t)));
        text(delta, "content").ifPresent(t -> pending.add(new ChatChunk.TextDelta(t)));
        if (choice.hasNonNull("finish_reason")) {
            finishReason = choice.get("finish_reason").asText();
        }
    }

    private void finish() {
        if (finished) {
            return;
        }
        finished = true;
        if (finishReason == null) {
            throw new ChatException("模型输出在结束之前中断了");
        }
        pending.add(new ChatChunk.Finished("length".equals(finishReason) ? FinishReason.MAX_TOKENS : FinishReason.END_TURN, usage));
    }

    private static Optional<String> text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isEmpty() ? Optional.empty() : Optional.of(value.asText());
    }

    private static String abbreviate(String text) {
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }
}
