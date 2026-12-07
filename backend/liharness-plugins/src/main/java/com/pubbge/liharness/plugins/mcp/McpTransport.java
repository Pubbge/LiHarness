package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.function.Consumer;

/**
 * MCP 的传输层：只负责把 JSON-RPC 消息送出去、把收到的消息交给 {@link McpClient}，不关心消息含义。
 *
 * <p>目前有三种实现：{@link StdioTransport}（本机子进程）、{@link StreamableHttpTransport}（Streamable HTTP，
 * 当前规范推荐的远程传输）和 {@link SseTransport}（2024-11-05 版的 HTTP + SSE，部分老服务器仍在用）。
 */
interface McpTransport extends AutoCloseable {

    /**
     * 开始接收消息。必须在第一次 {@link #send} 之前调用，且只调用一次。
     *
     * @param onMessage 收到的每条 JSON-RPC 消息（响应、通知、服务器发起的请求）
     * @param onClosed  连接意外断开时调用一次，参数是原因
     */
    void start(Consumer<JsonNode> onMessage, Consumer<IOException> onClosed) throws IOException;

    /**
     * 发送一条消息。实现可以异步发送；发送失败且消息带 id 时，应当以同 id 的 JSON-RPC 错误响应回报，
     * 这样等待中的请求能立即失败，而不是等到超时。
     */
    void send(JsonNode message) throws IOException;

    /** 初始化请求里提出的协议版本。HTTP 传输要求的版本更新，见各实现。 */
    default String preferredProtocolVersion() {
        return "2024-11-05";
    }

    /** 初始化完成，告知双方最终商定的协议版本。HTTP 传输之后每个请求都要在头里带上它。 */
    default void negotiated(String protocolVersion) {
    }

    /** 连接是否还可用。 */
    boolean alive();

    /** 用于面板显示的连接描述，例如启动命令或 URL。 */
    String describe();

    @Override
    void close();
}
