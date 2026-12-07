package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.lang.System.Logger.Level;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * MCP 客户端：在 {@link McpTransport} 之上做 JSON-RPC 的请求与响应配对、初始化握手。
 * 收到的响应按 id 交给等待中的请求；服务器发来的 ping 请求回一个空结果，其他请求回“方法不存在”。线程安全。
 */
final class McpClient implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(McpClient.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final McpTransport transport;
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private volatile String serverName = "";

    private McpClient(McpTransport transport) {
        this.transport = transport;
    }

    /** 建立连接并完成初始化握手。失败时关闭传输并抛出异常。 */
    static McpClient connect(McpTransport transport, Duration timeout) throws IOException {
        McpClient client = new McpClient(transport);
        try {
            transport.start(client::receive, client::closedUnexpectedly);
            ObjectNode params = MAPPER.createObjectNode().put("protocolVersion", transport.preferredProtocolVersion());
            params.putObject("capabilities");
            params.putObject("clientInfo").put("name", "liharness").put("version", "0.1.0");
            JsonNode result = client.request("initialize", params, timeout);
            client.serverName = result.path("serverInfo").path("name").asText("");
            transport.negotiated(result.path("protocolVersion").asText(transport.preferredProtocolVersion()));
            client.notify("notifications/initialized");
            return client;
        } catch (IOException | RuntimeException e) {
            client.close();
            throw e;
        }
    }

    String serverName() {
        return serverName;
    }

    boolean alive() {
        return transport.alive();
    }

    String describe() {
        return transport.describe();
    }

    JsonNode listTools(Duration timeout) throws IOException {
        return request("tools/list", MAPPER.createObjectNode(), timeout).path("tools");
    }

    /** 调用远端工具，返回 MCP 的 result：content 数组与可选的 isError。 */
    JsonNode callTool(String name, JsonNode arguments, Duration timeout) throws IOException {
        ObjectNode params = MAPPER.createObjectNode().put("name", name);
        params.set("arguments", arguments);
        return request("tools/call", params, timeout);
    }

    JsonNode request(String method, JsonNode params, Duration timeout) throws IOException {
        long id = ids.incrementAndGet();
        CompletableFuture<JsonNode> response = new CompletableFuture<>();
        pending.put(id, response);
        ObjectNode message = MAPPER.createObjectNode().put("jsonrpc", "2.0").put("id", id).put("method", method);
        message.set("params", params);
        try {
            transport.send(message);
            JsonNode reply = response.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (reply.has("error")) {
                throw new IOException(method + " 失败：" + reply.get("error").path("message").asText(reply.get("error").toString()));
            }
            return reply.path("result");
        } catch (TimeoutException e) {
            throw new IOException(method + " 超时（" + timeout.toSeconds() + " 秒）");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(method + " 被中断");
        } catch (ExecutionException e) {
            throw new IOException(method + " 失败：" + e.getCause().getMessage(), e.getCause());
        } finally {
            pending.remove(id);
        }
    }

    @Override
    public void close() {
        transport.close();
        pending.values().forEach(f -> f.completeExceptionally(new IOException("连接已关闭")));
    }

    private void notify(String method) throws IOException {
        transport.send(MAPPER.createObjectNode().put("jsonrpc", "2.0").put("method", method));
    }

    private void receive(JsonNode message) {
        JsonNode id = message.get("id");
        if (id != null && (message.has("result") || message.has("error"))) {
            CompletableFuture<JsonNode> waiting = pending.get(id.asLong());
            if (waiting != null) {
                waiting.complete(message);
            }
        } else if (id != null && message.has("method")) {
            answerServerRequest(id, message.get("method").asText());
        }
        // 其余是通知（进度、日志、列表变化），桥接工具用不到，忽略
    }

    private void answerServerRequest(JsonNode id, String method) {
        ObjectNode reply = MAPPER.createObjectNode().put("jsonrpc", "2.0");
        reply.set("id", id);
        if (method.equals("ping")) {
            reply.putObject("result");
        } else {
            reply.putObject("error").put("code", -32601).put("message", "客户端不支持 " + method);
        }
        try {
            transport.send(reply);
        } catch (IOException e) {
            LOG.log(Level.DEBUG, "回复服务器请求 " + method + " 失败：" + e.getMessage());
        }
    }

    private void closedUnexpectedly(IOException reason) {
        pending.values().forEach(f -> f.completeExceptionally(reason));
    }
}
