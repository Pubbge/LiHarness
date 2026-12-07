package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 启动本机子进程，通过它的标准输入输出收发消息：每行一条 JSON-RPC 消息。 */
final class StdioTransport implements McpTransport {

    private static final System.Logger LOG = System.getLogger(StdioTransport.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<String> command;
    private final Map<String, String> env;
    private final Path cwd;
    private Process process;
    private OutputStream stdin;

    StdioTransport(List<String> command, Map<String, String> env, Path cwd) {
        this.command = List.copyOf(command);
        this.env = Map.copyOf(env);
        this.cwd = cwd;
    }

    @Override
    public void start(Consumer<JsonNode> onMessage, Consumer<IOException> onClosed) throws IOException {
        ProcessBuilder builder = new ProcessBuilder(command).directory(cwd.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().putAll(env);
        process = builder.start();
        stdin = process.getOutputStream();
        Thread reader = new Thread(() -> readLoop(onMessage, onClosed), "liharness-mcp-stdio");
        reader.setDaemon(true);
        reader.start();
    }

    @Override
    public synchronized void send(JsonNode message) throws IOException {
        stdin.write((MAPPER.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8));
        stdin.flush();
    }

    @Override
    public boolean alive() {
        return process != null && process.isAlive();
    }

    @Override
    public String describe() {
        return String.join(" ", command);
    }

    @Override
    public void close() {
        if (process == null) {
            return;
        }
        process.destroy();
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
        }
    }

    private void readLoop(Consumer<JsonNode> onMessage, Consumer<IOException> onClosed) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    onMessage.accept(MAPPER.readTree(line));
                } catch (IOException e) {
                    LOG.log(Level.DEBUG, "忽略 MCP 服务器输出的非 JSON 行：" + line);
                }
            }
        } catch (IOException e) {
            // 进程退出时流被关闭，属于正常结束
        }
        onClosed.accept(new IOException("MCP 服务器进程已退出"));
    }
}
