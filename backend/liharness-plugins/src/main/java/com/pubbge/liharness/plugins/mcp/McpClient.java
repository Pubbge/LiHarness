package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 通过子进程的标准输入输出与 MCP 服务器通信：每行一条 JSON-RPC 消息。
 * 读线程把响应按 id 交给等待中的请求，通知类消息忽略。线程安全。
 */
final class McpClient implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(McpClient.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();
    static final String PROTOCOL_VERSION = "2024-11-05";

    private final Process process;
    private final OutputStream stdin;
    private final Map<Long, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();
    private volatile String serverName = "";

    private McpClient(Process process) {
        this.process = process;
        this.stdin = process.getOutputStream();
        Thread reader = new Thread(this::readLoop, "liharness-mcp-reader");
        reader.setDaemon(true);
        reader.start();
    }

    /** 启动服务器进程并完成初始化握手。 */
    static McpClient start(List<String> command, Map<String, String> env, Path cwd, Duration timeout) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().putAll(env);
        McpClient client = new McpClient(builder.start());
        try {
            ObjectNode params = MAPPER.createObjectNode().put("protocolVersion", PROTOCOL_VERSION);
            params.putObject("capabilities");
            params.putObject("clientInfo").put("name", "liharness").put("version", "0.1.0");
            JsonNode result = client.request("initialize", params, timeout);
            client.serverName = result.path("serverInfo").path("name").asText("");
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
        return process.isAlive();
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
            send(message);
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
        process.destroy();
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
        pending.values().forEach(f -> f.completeExceptionally(new IOException("连接已关闭")));
    }

    private void notify(String method) throws IOException {
        send(MAPPER.createObjectNode().put("jsonrpc", "2.0").put("method", method));
    }

    private synchronized void send(JsonNode message) throws IOException {
        stdin.write((MAPPER.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8));
        stdin.flush();
    }

    private void readLoop() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    JsonNode message = MAPPER.readTree(line);
                    if (message.has("id") && (message.has("result") || message.has("error"))) {
                        CompletableFuture<JsonNode> waiting = pending.get(message.get("id").asLong());
                        if (waiting != null) {
                            waiting.complete(message);
                        }
                    }
                } catch (IOException e) {
                    LOG.log(Level.DEBUG, "忽略 MCP 服务器输出的非 JSON 行：" + line);
                }
            }
        } catch (IOException e) {
            // 进程退出时流被关闭，属于正常结束
        }
        pending.values().forEach(f -> f.completeExceptionally(new IOException("MCP 服务器已退出")));
    }
}
