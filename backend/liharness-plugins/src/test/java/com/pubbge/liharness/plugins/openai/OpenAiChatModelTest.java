package com.pubbge.liharness.plugins.openai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatResponse;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.ToolCall;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class OpenAiChatModelTest {

    private HttpServer server;
    private final List<String> requests = new ArrayList<>();
    private final IdleWatch idleWatch = new IdleWatch();

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        idleWatch.close();
    }

    @Test
    void assemblesTextReasoningAndUsage() throws Exception {
        serve(200, """
            data: {"choices":[{"delta":{"reasoning_content":"想一想"}}]}

            data: {"choices":[{"delta":{"content":"你"}}]}

            data: {"choices":[{"delta":{"content":"好"},"finish_reason":"stop"}]}

            data: {"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":3}}

            data: [DONE]

            """);

        ChatResponse response = model("high").stream(request(), CancellationToken.NONE).collect(chunk -> { });

        assertEquals("你好", response.text());
        assertEquals("想一想", response.reasoning());
        assertEquals(FinishReason.END_TURN, response.finishReason());
        assertEquals(new TokenUsage(12, 3), response.usage());
        assertTrue(requests.get(0).contains("\"reasoning_effort\":\"high\""));
        assertTrue(requests.get(0).contains("\"stream\":true"));
    }

    @Test
    void joinsToolCallFragmentsEvenWhenFinishReasonSaysStop() throws Exception {
        serve(200, """
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","function":{"name":"get_weather","arguments":"{\\"ci"}}]}}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"ty\\":\\"北京\\"}"}}]}}]}

            data: {"choices":[{"delta":{},"finish_reason":"stop"}]}

            data: [DONE]

            """);

        ChatResponse response = model(null).stream(request(), CancellationToken.NONE).collect(chunk -> { });

        assertEquals(List.of(new ToolCall("c1", "get_weather", "{\"city\":\"北京\"}")), response.toolCalls());
        assertEquals(FinishReason.TOOL_USE, response.finishReason());
        assertTrue(!requests.get(0).contains("reasoning_effort"));
    }

    @Test
    void classifiesHttpErrors() throws Exception {
        serve(401, "{\"error\":{\"message\":\"invalid key\"}}");

        ChatException e = assertThrows(ChatException.class, () -> model(null).stream(request(), CancellationToken.NONE));

        assertEquals(ChatException.Kind.AUTHENTICATION, e.kind());
        assertTrue(e.getMessage().contains("invalid key"));
    }

    @Test
    void reportsStreamsThatEndWithoutFinishing() throws Exception {
        serve(200, "data: {\"choices\":[{\"delta\":{\"content\":\"半\"}}]}\n\n");

        ChatException e = assertThrows(ChatException.class,
            () -> model(null).stream(request(), CancellationToken.NONE).collect(chunk -> { }));

        assertEquals(ChatException.Kind.NETWORK, e.kind());
    }

    private OpenAiChatModel model(String effort) {
        URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions");
        return new OpenAiChatModel(HttpClient.newHttpClient(), endpoint, "k", "m", false, effort, idleWatch);
    }

    private static ChatRequest request() {
        return new ChatRequest("系统", List.of(Message.user("你好")), List.of(), 100);
    }

    private void serve(int status, String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", status == 200 ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }
}
