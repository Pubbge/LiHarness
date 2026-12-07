package com.pubbge.liharness.plugins.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 用 JDK 自带的 HttpServer 模拟 MCP 服务器，验证两种 HTTP 传输。 */
class HttpTransportTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void streamableHttpWithJsonAndSseResponses() throws Exception {
        start("/mcp", exchange -> {
            JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
            if (!"Bearer t".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                reply(exchange, 401, "application/json", "{}");
                return;
            }
            if (!request.has("id")) {
                reply(exchange, 202, null, "");
                return;
            }
            exchange.getResponseHeaders().add("Mcp-Session-Id", "s1");
            String method = request.get("method").asText();
            if (!method.equals("initialize") && !"s1".equals(exchange.getRequestHeaders().getFirst("Mcp-Session-Id"))) {
                reply(exchange, 400, "text/plain", "缺少会话");
                return;
            }
            String response = MAPPER.writeValueAsString(answer(request));
            if (method.equals("tools/call")) {
                // 工具调用用 SSE 回复：先一条进度通知，再是响应
                reply(exchange, 200, "text/event-stream",
                    "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n"
                        + "event: message\ndata: " + response + "\n\n");
            } else {
                reply(exchange, 200, "application/json", response);
            }
        });

        try (McpClient client = McpClient.connect(new StreamableHttpTransport(url("/mcp"), Map.of("Authorization", "Bearer t")), TIMEOUT)) {
            assertEquals("fake", client.serverName());
            assertEquals("echo", client.listTools(TIMEOUT).get(0).path("name").asText());
            JsonNode result = client.callTool("echo", MAPPER.readTree("{\"text\":\"hi\"}"), TIMEOUT);
            assertEquals("hi", result.path("content").get(0).path("text").asText());
        }

        IOException denied = assertThrows(IOException.class,
            () -> McpClient.connect(new StreamableHttpTransport(url("/mcp"), Map.of()), TIMEOUT));
        assertTrue(denied.getMessage().contains("401"), denied.getMessage());
    }

    @Test
    void legacySseTransport() throws Exception {
        BlockingQueue<String> outgoing = new LinkedBlockingQueue<>();
        start("/", exchange -> {
            if (exchange.getRequestMethod().equals("GET")) {
                exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write("event: endpoint\ndata: /messages?session=1\n\n".getBytes(StandardCharsets.UTF_8));
                    out.flush();
                    while (true) {
                        out.write(("event: message\ndata: " + outgoing.take() + "\n\n").getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                } catch (InterruptedException | IOException e) {
                    return;
                }
            }
            JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
            if (request.has("id")) {
                outgoing.add(MAPPER.writeValueAsString(answer(request)));
            }
            reply(exchange, 202, null, "");
        });

        try (McpClient client = McpClient.connect(new SseTransport(url("/sse"), Map.of()), TIMEOUT)) {
            assertEquals("fake", client.serverName());
            assertEquals(1, client.listTools(TIMEOUT).size());
        }
    }

    private static JsonNode answer(JsonNode request) {
        ObjectNode reply = MAPPER.createObjectNode().put("jsonrpc", "2.0");
        reply.set("id", request.get("id"));
        ObjectNode result = reply.putObject("result");
        switch (request.get("method").asText()) {
            case "initialize" -> {
                result.put("protocolVersion", request.path("params").path("protocolVersion").asText());
                result.putObject("serverInfo").put("name", "fake");
            }
            case "tools/list" -> result.putArray("tools").addObject().put("name", "echo");
            case "tools/call" -> result.putArray("content").addObject().put("type", "text")
                .put("text", request.path("params").path("arguments").path("text").asText());
            default -> {
            }
        }
        return reply;
    }

    private void start(String path, Handler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            try {
                handler.handle(exchange);
            } finally {
                exchange.close();
            }
        });
        // 守护线程：SSE 处理器会一直阻塞到连接断开，不能拖住测试进程退出
        server.setExecutor(Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            return thread;
        }));
        server.start();
    }

    private URI url(String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    private static void reply(HttpExchange exchange, int status, String type, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        if (type != null) {
            exchange.getResponseHeaders().add("Content-Type", type);
        }
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
    }

    @FunctionalInterface
    private interface Handler {
        void handle(HttpExchange exchange) throws IOException;
    }
}
