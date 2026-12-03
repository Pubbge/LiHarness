package com.pubbge.liharness.server.web;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatResponse;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.runtime.Harness;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 把前端传来的整段对话发给当前模型，以 SSE 逐段推回回答。后端不保存对话。
 *
 * <p>事件依次为：{@code started}（带回合 id，用于停止）、若干 {@code delta} 与 {@code reasoning}，
 * 最后是 {@code done}、{@code cancelled} 或 {@code error} 之一。
 */
@RestController
class ChatController {

    private final Harness harness;
    private final ExecutorService executor;
    private final Map<String, CancellationToken> running = new ConcurrentHashMap<>();

    ChatController(Harness harness, ExecutorService turnExecutor) {
        this.harness = harness;
        this.executor = turnExecutor;
    }

    /**
     * 对话为空或最后一条不是用户消息返回 400；没有可用模型返回 422。之后的一切结果都以事件推送。
     */
    @PostMapping("/api/chat")
    SseEmitter chat(@RequestBody Conversation request) {
        List<Message> messages = toMessages(request);
        ResolvedModel model = harness.models().resolve(harness.models().defaultModel());
        String turnId = UUID.randomUUID().toString();
        CancellationToken cancel = new CancellationToken();
        running.put(turnId, cancel);
        SseEmitter emitter = new SseEmitter(0L);
        emitter.onCompletion(cancel::cancel);
        emitter.onError(error -> cancel.cancel());
        executor.execute(() -> {
            try {
                run(model, messages, turnId, cancel, emitter);
            } finally {
                running.remove(turnId);
            }
        });
        return emitter;
    }

    /** 请求停止一个回合。回合不存在或已结束时返回 404。 */
    @DeleteMapping("/api/turns/{turnId}")
    ResponseEntity<Void> cancel(@PathVariable String turnId) {
        CancellationToken cancel = running.get(turnId);
        if (cancel == null) {
            return ResponseEntity.notFound().build();
        }
        cancel.cancel();
        return ResponseEntity.accepted().build();
    }

    /** 在回合线程上调用模型并逐段发给前端。前端断开时发送失败，回合随之取消。 */
    private static void run(ResolvedModel model, List<Message> messages, String turnId, CancellationToken cancel,
            SseEmitter emitter) {
        try {
            send(emitter, "started", Map.of("turnId", turnId, "model", model.id().toString()));
            ChatRequest request = new ChatRequest("", messages, model.info().maxOutputTokens());
            ChatResponse response = model.model().stream(request, cancel).collect(chunk -> {
                if (chunk instanceof ChatChunk.TextDelta delta) {
                    send(emitter, "delta", Map.of("text", delta.text()));
                } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
                    send(emitter, "reasoning", Map.of("text", delta.text()));
                }
            });
            send(emitter, "done", new Done(model.id().toString(), response.finishReason(), response.usage()));
            emitter.complete();
        } catch (CancelledException e) {
            finish(emitter, "cancelled", Map.of());
        } catch (ChatException e) {
            finish(emitter, "error", new Failure(e.getMessage(), e.kind(), e.kind().retryable()));
        } catch (UncheckedIOException e) {
            cancel.cancel();
            abandon(emitter, e);
        }
    }

    /** 发出最后一个事件并结束响应；前端已经断开时忽略。 */
    private static void finish(SseEmitter emitter, String name, Object data) {
        try {
            send(emitter, name, data);
            emitter.complete();
        } catch (UncheckedIOException e) {
            abandon(emitter, e);
        }
    }

    /** 前端已经断开。连接可能已被容器关闭，这时再结束响应会抛 IllegalStateException，忽略即可。 */
    private static void abandon(SseEmitter emitter, Exception cause) {
        try {
            emitter.completeWithError(cause);
        } catch (IllegalStateException ignored) {
            // 容器已经处理了断开
        }
    }

    private static void send(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            throw new UncheckedIOException(e instanceof IOException io ? io : new IOException(e));
        }
    }

    private static List<Message> toMessages(Conversation request) {
        List<Line> lines = request.messages() == null ? List.of() : request.messages();
        if (lines.isEmpty() || !"user".equals(lines.get(lines.size() - 1).role())) {
            throw new BadRequestException("对话的最后一条必须是用户消息");
        }
        List<Message> messages = new ArrayList<>(lines.size());
        for (Line line : lines) {
            messages.add(switch (line.role() == null ? "" : line.role()) {
                case "user" -> Message.user(line.text());
                case "assistant" -> Message.assistant(line.text());
                default -> throw new BadRequestException("未知的角色：" + line.role());
            });
        }
        return messages;
    }

    /** 一条消息，role 为 user 或 assistant。 */
    record Line(String role, String text) {
    }

    record Conversation(List<Line> messages) {
    }

    record Done(String model, FinishReason finishReason, TokenUsage usage) {
    }

    /**
     * @param retryable 稍后重试可能成功，例如限流、网络波动
     */
    record Failure(String message, ChatException.Kind kind, boolean retryable) {
    }
}
