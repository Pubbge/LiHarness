package com.pubbge.liharness.server.openai;

import com.pubbge.liharness.server.llm.ChatException;
import com.pubbge.liharness.server.llm.ChatStream;
import com.pubbge.liharness.server.llm.Message;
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
import java.util.List;
import org.springframework.stereotype.Component;

/** 以流式方式调用 OpenAI 兼容的 Chat Completions 接口。线程安全。 */
@Component
public class OpenAiChatModel {

    /** 等待响应头的上限。慢模型生成第一个字之前可能要想很久，所以留得比较宽。 */
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);

    private final OpenAiProperties properties;
    private final HttpClient http;

    public OpenAiChatModel(OpenAiProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    }

    /**
     * 发起一次调用并返回响应流。连接建立失败时直接抛出，建立之后的失败从流中抛出。
     *
     * @throws ChatException 没有配置 API Key、连接失败或服务端返回错误
     */
    public ChatStream stream(List<Message> messages) {
        String apiKey = properties.apiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new ChatException("没有配置 API Key：设置环境变量 GLM_API_KEY 后重新启动");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.baseUrl() + "/chat/completions"))
            .timeout(RESPONSE_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("Authorization", "Bearer " + apiKey)
            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(properties.model(), messages)))
            .build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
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
