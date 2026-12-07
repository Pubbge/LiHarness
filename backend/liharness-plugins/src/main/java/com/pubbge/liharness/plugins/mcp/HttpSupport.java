package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** 两种 HTTP 传输共用的小工具。 */
final class HttpSupport {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(15);
    /** 等待响应头的上限。响应体是 SSE 流时，流本身不受这个限制，由调用方的请求超时兜底。 */
    static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(60);

    private HttpSupport() {
    }

    static HttpClient client() {
        // 固定 HTTP/1.1：不少 MCP 服务器跑在不支持 h2c 升级的反向代理后面
        return HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    }

    /** 守护线程池：后端退出时不会因为某个卡住的 HTTP 请求而无法结束。 */
    static ExecutorService executor(String name) {
        return Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    /** 把收到的 JSON 交给监听者。批量消息（JSON 数组）拆开逐条交付。 */
    static void dispatch(String json, Consumer<JsonNode> onMessage) throws IOException {
        if (json == null || json.isBlank()) {
            return;
        }
        JsonNode node = MAPPER.readTree(json);
        if (node.isArray()) {
            node.forEach(onMessage);
        } else if (node.isObject()) {
            onMessage.accept(node);
        }
    }

    /** 构造一条 JSON-RPC 错误响应，让等待这个 id 的请求立即失败。 */
    static JsonNode errorResponse(JsonNode id, String message) {
        ObjectNode reply = MAPPER.createObjectNode().put("jsonrpc", "2.0");
        reply.set("id", id);
        reply.putObject("error").put("code", -32000).put("message", message);
        return reply;
    }

    /** 读取错误响应体的开头，拼进错误信息里方便排查。 */
    static String preview(InputStream body) {
        try (body) {
            byte[] bytes = body.readNBytes(500);
            String text = new String(bytes, StandardCharsets.UTF_8).strip();
            return text.isEmpty() ? "" : "：" + text;
        } catch (IOException e) {
            return "";
        }
    }

    /** 把网络异常翻译成用户看得懂的话。 */
    static String explain(String url, IOException e) {
        if (e instanceof ConnectException) {
            return "无法连接 " + url + "，请确认服务器已经启动、地址和端口正确";
        }
        if (e instanceof HttpTimeoutException) {
            return "连接 " + url + " 超时";
        }
        String message = e.getMessage();
        return "访问 " + url + " 失败：" + (message == null ? e.getClass().getSimpleName() : message);
    }

    static String httpError(int status, String preview) {
        String hint = switch (status) {
            case 401, 403 -> "（认证失败，请检查请求头里的令牌）";
            case 404 -> "（地址不存在，请检查 URL 的路径，常见的是 /mcp 或 /sse）";
            case 405 -> "（服务器不接受这种请求，可能需要换一种传输方式）";
            default -> "";
        };
        return "HTTP " + status + hint + preview;
    }
}
