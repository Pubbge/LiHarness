package com.pubbge.liharness.server.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.server.llm.ChatException;
import com.pubbge.liharness.server.llm.ChatResponse;
import com.pubbge.liharness.server.llm.Message;
import com.pubbge.liharness.server.llm.TokenUsage;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

/** 调用 OpenAI 兼容的 Chat Completions 接口，等模型说完后一次性返回。线程安全。 */
@Component
public class OpenAiChatModel {

    /** 等待完整回答的上限。长回答可能要生成一两分钟。 */
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);

    private static final ObjectMapper MAPPER = new ObjectMapper();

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
     * @throws ChatException 没有配置 API Key、连接失败、服务端返回错误或响应无法解析
     */
    public ChatResponse call(List<Message> messages) {
        String apiKey = properties.apiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new ChatException("没有配置 API Key：设置环境变量 GLM_API_KEY 后重新启动");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.baseUrl() + "/chat/completions"))
            .timeout(RESPONSE_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + apiKey)
            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(properties.model(), messages)))
            .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new ChatException("等待模型响应超时", e);
        } catch (IOException e) {
            throw new ChatException("无法连接模型服务：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChatException("调用被中断", e);
        }
        if (response.statusCode() != 200) {
            throw new ChatException("模型服务返回 HTTP " + response.statusCode() + "：" + abbreviate(response.body()));
        }
        return parse(response.body());
    }

    private static ChatResponse parse(String body) {
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (JsonProcessingException e) {
            throw new ChatException("模型服务的响应不是合法的 JSON：" + abbreviate(body), e);
        }
        JsonNode message = root.path("choices").path(0).path("message");
        if (message.isMissingNode()) {
            throw new ChatException("模型服务的响应里没有 choices[0].message：" + abbreviate(body));
        }
        JsonNode usage = root.path("usage");
        return new ChatResponse(message.path("content").asText(""),
            new TokenUsage(usage.path("prompt_tokens").asLong(), usage.path("completion_tokens").asLong()));
    }

    private static String abbreviate(String text) {
        String trimmed = text == null ? "" : text.strip();
        return trimmed.length() > 200 ? trimmed.substring(0, 200) + "…" : trimmed;
    }
}
