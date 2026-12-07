package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger.Level;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Streamable HTTP 传输（MCP 2025-03-26 起）：每条消息单独 POST 到同一个地址。
 * 服务器对请求的回复可能直接是 JSON，也可能是一条 SSE 流（流里先推进度通知，最后是响应）；
 * 对通知的回复是 202，没有响应体。
 *
 * <p>服务器在初始化响应里通过 {@code Mcp-Session-Id} 头分配会话，之后每个请求都要带上；关闭时发 DELETE 结束会话。
 * 规范里可选的 GET 推送流（服务器主动发消息）这里不打开：桥接工具用不到。
 */
final class StreamableHttpTransport implements McpTransport {

    private static final System.Logger LOG = System.getLogger(StreamableHttpTransport.class.getName());

    private final URI url;
    private final Map<String, String> headers;
    private final HttpClient http = HttpSupport.client();
    private final ExecutorService executor = HttpSupport.executor("liharness-mcp-http");
    private final Set<InputStream> openStreams = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile String sessionId;
    private volatile String protocolVersion;
    private Consumer<JsonNode> onMessage;

    StreamableHttpTransport(URI url, Map<String, String> headers) {
        this.url = url;
        this.headers = Map.copyOf(headers);
    }

    @Override
    public void start(Consumer<JsonNode> onMessage, Consumer<IOException> onClosed) {
        this.onMessage = onMessage;
    }

    @Override
    public void send(JsonNode message) throws IOException {
        if (closed.get()) {
            throw new IOException("连接已关闭");
        }
        executor.execute(() -> post(message));
    }

    /** Streamable HTTP 从 2025-03-26 版开始才有，提出更早的版本没有意义。 */
    @Override
    public String preferredProtocolVersion() {
        return "2025-06-18";
    }

    @Override
    public void negotiated(String version) {
        protocolVersion = version;
    }

    @Override
    public boolean alive() {
        return !closed.get();
    }

    @Override
    public String describe() {
        return url.toString();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        String session = sessionId;
        if (session != null) {
            // 尽量通知服务器结束会话；服务器不支持（405）或已经不在了都无所谓
            try {
                HttpRequest.Builder delete = request().timeout(Duration.ofSeconds(3)).DELETE();
                http.send(delete.build(), HttpResponse.BodyHandlers.discarding());
            } catch (IOException e) {
                LOG.log(Level.DEBUG, "结束 MCP 会话失败：" + e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        openStreams.forEach(stream -> {
            try {
                stream.close();
            } catch (IOException ignored) {
                // 正在关闭，忽略
            }
        });
        executor.shutdownNow();
    }

    private void post(JsonNode message) {
        JsonNode id = message.get("id");
        try {
            HttpRequest request = request()
                .timeout(HttpSupport.RESPONSE_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(HttpSupport.MAPPER.writeValueAsString(message)))
                .build();
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            response.headers().firstValue("Mcp-Session-Id").ifPresent(value -> sessionId = value);
            int status = response.statusCode();
            if (status == 202 || status == 204) {
                response.body().close();
                return;
            }
            if (status >= 400) {
                String reason = status == 404 && sessionId != null
                    ? "服务器上的会话已经失效，请在 MCP 设置里重新连接"
                    : HttpSupport.httpError(status, HttpSupport.preview(response.body()));
                fail(id, reason);
                return;
            }
            String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
            if (type.startsWith("text/event-stream")) {
                readStream(response.body(), id);
            } else {
                try (InputStream body = response.body()) {
                    HttpSupport.dispatch(new String(body.readAllBytes(), StandardCharsets.UTF_8), onMessage);
                }
            }
        } catch (IOException e) {
            if (!closed.get()) {
                fail(id, HttpSupport.explain(url.toString(), e));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 读 SSE 流里的消息，直到拿到这次请求的响应为止，然后关掉流。 */
    private void readStream(InputStream body, JsonNode id) throws IOException {
        openStreams.add(body);
        try (body) {
            SseEvents.read(body, event -> {
                if (!event.name().equals("message")) {
                    return true;
                }
                boolean[] answered = {false};
                HttpSupport.dispatch(event.data(), message -> {
                    if (id != null && id.equals(message.get("id")) && (message.has("result") || message.has("error"))) {
                        answered[0] = true;
                    }
                    onMessage.accept(message);
                });
                return !answered[0];
            });
        } finally {
            openStreams.remove(body);
        }
    }

    private HttpRequest.Builder request() {
        HttpRequest.Builder builder = HttpRequest.newBuilder(url);
        headers.forEach(builder::header);
        if (sessionId != null) {
            builder.header("Mcp-Session-Id", sessionId);
        }
        if (protocolVersion != null) {
            builder.header("MCP-Protocol-Version", protocolVersion);
        }
        return builder;
    }

    private void fail(JsonNode id, String reason) {
        if (id != null) {
            onMessage.accept(HttpSupport.errorResponse(id, reason));
        } else {
            LOG.log(Level.WARNING, "发送 MCP 通知失败：" + reason);
        }
    }
}
