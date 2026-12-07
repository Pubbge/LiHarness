package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** 以流式方式调用 OpenAI 兼容的 Chat Completions 接口。线程安全。 */
final class OpenAiChatModel implements ChatModel {

    /** 等待响应头的上限。慢模型生成第一个字之前可能要想很久，所以留得比较宽。 */
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);
    /** 流开始后两段数据之间的最长间隔。 */
    private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(120);

    private final HttpClient http;
    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final boolean vision;
    private final String reasoningEffort;
    private final IdleWatch idleWatch;

    /**
     * @param vision 模型能否看图；不能时用户上传的图片不放进请求
     */
    OpenAiChatModel(HttpClient http, URI endpoint, String apiKey, String model, boolean vision, String reasoningEffort,
            IdleWatch idleWatch) {
        this.http = http;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.model = model;
        this.vision = vision;
        this.reasoningEffort = reasoningEffort;
        this.idleWatch = idleWatch;
    }

    @Override
    public ChatStream stream(ChatRequest request, CancellationToken cancel) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
            .timeout(RESPONSE_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(model, request, reasoningEffort, vision)));
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        CompletableFuture<HttpResponse<InputStream>> pending =
            http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        var hook = cancel.onCancel(() -> pending.cancel(true));
        HttpResponse<InputStream> response;
        try {
            response = pending.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelledException();
        } catch (ExecutionException e) {
            throw failure(e.getCause());
        } catch (CancellationException e) {
            throw new CancelledException();
        } finally {
            hook.close();
        }
        if (response.statusCode() != 200) {
            throw OpenAiErrors.fromResponse(response.statusCode(), readAll(response.body()));
        }
        BufferedReader body = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        return new OpenAiChatStream(body, cancel, idleWatch, IDLE_TIMEOUT);
    }

    private static ChatException failure(Throwable cause) {
        if (cause instanceof HttpTimeoutException) {
            return new ChatException(ChatException.Kind.TIMEOUT, "等待模型响应超时", cause);
        }
        return new ChatException(ChatException.Kind.NETWORK, "无法连接模型服务：" + cause.getMessage(), cause);
    }

    private static String readAll(InputStream body) {
        try (body) {
            return new String(body.readNBytes(64 * 1024), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
