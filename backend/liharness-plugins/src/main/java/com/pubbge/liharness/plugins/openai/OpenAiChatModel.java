package com.pubbge.liharness.plugins.openai;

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

/** 以流式方式调用 OpenAI 兼容的 Chat Completions 接口。线程安全。 */
final class OpenAiChatModel implements ChatModel {

    /** 等待响应头的上限。慢模型生成第一个字之前可能要想很久，所以留得比较宽。 */
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);

    private final HttpClient http;
    private final URI endpoint;
    private final String apiKey;
    private final String model;

    OpenAiChatModel(HttpClient http, URI endpoint, String apiKey, String model) {
        this.http = http;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.model = model;
    }

    @Override
    public ChatStream stream(ChatRequest request) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
            .timeout(RESPONSE_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(model, request)));
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        HttpResponse<InputStream> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException e) {
            throw new ChatException("等待模型响应超时", e);
        } catch (IOException e) {
            throw new ChatException("无法连接模型服务：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChatException("调用被中断", e);
        }
        if (response.statusCode() != 200) {
            throw new ChatException("模型服务返回 HTTP " + response.statusCode() + "：" + readAll(response.body()));
        }
        return new OpenAiChatStream(new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8)));
    }

    private static String readAll(InputStream body) {
        try (body) {
            String text = new String(body.readNBytes(64 * 1024), StandardCharsets.UTF_8).strip();
            return text.length() > 200 ? text.substring(0, 200) + "…" : text;
        } catch (IOException e) {
            return "";
        }
    }
}
