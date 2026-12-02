package com.pubbge.liharness.server.web;

import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatResponse;
import com.pubbge.liharness.llm.ChatStream;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ResolvedModel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 把前端传来的整段对话发给模型，以 SSE 逐段推回回答。后端不保存对话。
 *
 * <p>事件：{@code delta} 正文片段，{@code reasoning} 思考过程片段，{@code done} 结束（带用量），{@code error} 失败。
 */
@RestController
class ChatController {

    private final ModelCatalog models;
    private final ExecutorService executor;

    ChatController(ModelCatalog models, ExecutorService turnExecutor) {
        this.models = models;
        this.executor = turnExecutor;
    }

    /**
     * 对话为空或最后一条不是用户消息返回 400；配置问题返回 422；连接模型失败返回 502。连接成功之后的失败以 error 事件推送。
     */
    @PostMapping("/api/chat")
    SseEmitter chat(@RequestBody Conversation request) {
        List<Message> messages = toMessages(request);
        ResolvedModel model = models.resolve(models.defaultModel());
        ChatStream stream = model.model().stream(new ChatRequest("", messages, model.info().maxOutputTokens()));
        SseEmitter emitter = new SseEmitter(0L);
        executor.execute(() -> forward(stream, model.id().toString(), emitter));
        return emitter;
    }

    /** 在回合线程上读完模型的流，逐段发给前端。前端断开时发送失败，流随之关闭。 */
    private static void forward(ChatStream stream, String model, SseEmitter emitter) {
        try {
            ChatResponse response = stream.collect(chunk -> {
                if (chunk instanceof ChatChunk.TextDelta delta) {
                    send(emitter, "delta", Map.of("text", delta.text()));
                } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
                    send(emitter, "reasoning", Map.of("text", delta.text()));
                }
            });
            send(emitter, "done", new Done(model, response.finishReason(), response.usage()));
            emitter.complete();
        } catch (ChatException e) {
            try {
                send(emitter, "error", Map.of("message", e.getMessage()));
                emitter.complete();
            } catch (UncheckedIOException ignored) {
                emitter.completeWithError(e);
            }
        } catch (UncheckedIOException e) {
            emitter.completeWithError(e);
        }
    }

    private static void send(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
}
