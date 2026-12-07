package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger.Level;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 旧版 HTTP + SSE 传输（MCP 2024-11-05）：先 GET 打开一条长连接的 SSE 流，服务器第一个 {@code endpoint} 事件
 * 告诉客户端往哪个地址 POST 消息；之后所有响应都从这条 SSE 流推回来，POST 本身只返回 202。
 *
 * <p>新服务器应当用 Streamable HTTP，这里只为兼容还没升级的服务器。
 */
final class SseTransport implements McpTransport {

    private static final System.Logger LOG = System.getLogger(SseTransport.class.getName());

    private final URI url;
    private final Map<String, String> headers;
    private final HttpClient http = HttpSupport.client();
    private final ExecutorService executor = HttpSupport.executor("liharness-mcp-sse");
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CompletableFuture<URI> endpoint = new CompletableFuture<>();
    private volatile InputStream stream;
    private Consumer<JsonNode> onMessage;

    SseTransport(URI url, Map<String, String> headers) {
        this.url = url;
        this.headers = Map.copyOf(headers);
    }

    @Override
    public void start(Consumer<JsonNode> onMessage, Consumer<IOException> onClosed) throws IOException {
        this.onMessage = onMessage;
        HttpRequest.Builder builder = HttpRequest.newBuilder(url).timeout(HttpSupport.RESPONSE_TIMEOUT)
            .header("Accept", "text/event-stream").GET();
        headers.forEach(builder::header);
        HttpResponse<InputStream> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw new IOException(HttpSupport.explain(url.toString(), e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("连接被中断");
        }
        if (response.statusCode() >= 400) {
            throw new IOException(HttpSupport.httpError(response.statusCode(), HttpSupport.preview(response.body())));
        }
        String type = response.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
        if (!type.startsWith("text/event-stream")) {
            response.body().close();
            throw new IOException("服务器返回的不是 SSE 流（Content-Type: " + type + "），试试 Streamable HTTP 传输");
        }
        stream = response.body();
        executor.execute(() -> readLoop(onClosed));
        try {
            endpoint.get(HttpSupport.RESPONSE_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            close();
            throw new IOException("服务器没有发送 endpoint 事件，可能不是 SSE 传输的服务器，试试 Streamable HTTP");
        } catch (ExecutionException e) {
            close();
            throw new IOException(e.getCause().getMessage(), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            close();
            throw new IOException("连接被中断");
        }
    }

    @Override
    public void send(JsonNode message) throws IOException {
        if (closed.get()) {
            throw new IOException("连接已关闭");
        }
        URI target = endpoint.getNow(null);
        executor.execute(() -> post(target, message));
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
        InputStream current = stream;
        if (current != null) {
            try {
                current.close();
            } catch (IOException ignored) {
                // 正在关闭，忽略
            }
        }
        endpoint.completeExceptionally(new IOException("连接已关闭"));
        executor.shutdownNow();
    }

    private void readLoop(Consumer<IOException> onClosed) {
        try (InputStream in = stream) {
            SseEvents.read(in, event -> {
                if (event.name().equals("endpoint")) {
                    endpoint.complete(url.resolve(event.data().strip()));
                } else if (event.name().equals("message")) {
                    try {
                        HttpSupport.dispatch(event.data(), onMessage);
                    } catch (IOException e) {
                        LOG.log(Level.DEBUG, "忽略无法解析的 SSE 消息：" + event.data());
                    }
                }
                return true;
            });
        } catch (IOException e) {
            // 关闭时流被中断，属于正常结束
        }
        if (!closed.get()) {
            endpoint.completeExceptionally(new IOException("SSE 连接在收到 endpoint 之前就断开了"));
            onClosed.accept(new IOException("与 " + url + " 的 SSE 连接已断开"));
            closed.set(true);
        }
    }

    private void post(URI target, JsonNode message) {
        JsonNode id = message.get("id");
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(target).timeout(HttpSupport.RESPONSE_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(HttpSupport.MAPPER.writeValueAsString(message)));
            headers.forEach(builder::header);
            HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() >= 400) {
                fail(id, HttpSupport.httpError(response.statusCode(), HttpSupport.preview(response.body())));
            } else {
                response.body().close();
            }
        } catch (IOException e) {
            if (!closed.get()) {
                fail(id, HttpSupport.explain(target.toString(), e));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void fail(JsonNode id, String reason) {
        if (id != null) {
            onMessage.accept(HttpSupport.errorResponse(id, reason));
        } else {
            LOG.log(Level.WARNING, "发送 MCP 通知失败：" + reason);
        }
    }
}
