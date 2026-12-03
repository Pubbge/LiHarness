package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.kernel.Registration;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatStream;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.TokenUsage;
import java.io.BufferedReader;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * 把 SSE 响应体解析成 {@link ChatChunk}。一个 SSE 事件可能产生多个片段，多出来的先缓存，下次 {@link #next()} 再返回。
 *
 * <p>结束标记 {@link ChatChunk.Finished} 在收到 {@code [DONE]} 或流结束时发出：用量通常在最后一个事件里单独到达，
 * 所以不能一看到 finish_reason 就结束。部分服务在返回工具调用时 finish_reason 仍写 stop，这里按是否出现过
 * 工具调用来纠正。
 *
 * <p>超过 idleTimeout 没有收到任何数据时以 TIMEOUT 失败；取消令牌被取消时关闭连接，使阻塞的读取立即返回。
 */
final class OpenAiChatStream implements ChatStream {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final BufferedReader body;
    private final CancellationToken cancel;
    private final Registration cancelHook;
    private final Registration idleHook;
    private final Deque<ChatChunk> pending = new ArrayDeque<>();
    private String finishReason;
    private TokenUsage usage = TokenUsage.ZERO;
    private boolean sawToolCall;
    private boolean finished;
    private volatile boolean timedOut;

    OpenAiChatStream(BufferedReader body, CancellationToken cancel, IdleWatch idleWatch, Duration idleTimeout) {
        this.body = body;
        this.cancel = cancel;
        this.cancelHook = cancel.onCancel(this::closeQuietly);
        this.idleHook = idleWatch.watch(idleTimeout, () -> {
            timedOut = true;
            closeQuietly();
        });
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
        cancelHook.close();
        idleHook.close();
        closeQuietly();
    }

    private String readLine() {
        try {
            String line = body.readLine();
            IdleWatch.touch(idleHook);
            return line;
        } catch (IOException e) {
            cancel.throwIfCancelled();
            if (timedOut) {
                throw new ChatException(ChatException.Kind.TIMEOUT, "模型长时间没有输出，连接已断开");
            }
            throw new ChatException(ChatException.Kind.NETWORK, "读取模型输出时连接中断：" + e.getMessage(), e);
        }
    }

    private void parse(String data) {
        JsonNode event;
        try {
            event = MAPPER.readTree(data);
        } catch (JsonProcessingException e) {
            throw new ChatException(ChatException.Kind.PROTOCOL, "模型返回了无法解析的数据：" + abbreviate(data), e);
        }
        if (event.has("error")) {
            throw new ChatException(ChatException.Kind.SERVER, "模型服务报错：" + event.get("error").path("message").asText(event.get("error").toString()));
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
        for (JsonNode call : delta.path("tool_calls")) {
            sawToolCall = true;
            JsonNode function = call.path("function");
            pending.add(new ChatChunk.ToolCallDelta(call.path("index").asInt(0), textOrNull(call, "id"),
                textOrNull(function, "name"), textOrNull(function, "arguments")));
        }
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
            throw new ChatException(ChatException.Kind.NETWORK, "模型输出在结束之前中断了");
        }
        pending.add(new ChatChunk.Finished(reason(), usage));
    }

    private FinishReason reason() {
        if (sawToolCall || "tool_calls".equals(finishReason) || "function_call".equals(finishReason)) {
            return FinishReason.TOOL_USE;
        }
        return "length".equals(finishReason) ? FinishReason.MAX_TOKENS : FinishReason.END_TURN;
    }

    private void closeQuietly() {
        try {
            body.close();
        } catch (IOException e) {
            // 关闭失败不影响结果：连接要么已经断开，要么会被垃圾回收
        }
    }

    private static Optional<String> text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isEmpty() ? Optional.empty() : Optional.of(value.asText());
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String abbreviate(String text) {
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }
}
