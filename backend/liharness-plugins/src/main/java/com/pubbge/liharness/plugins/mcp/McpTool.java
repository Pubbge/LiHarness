package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** 把 MCP 服务器上的一个工具桥接成本地工具，名字为 {@code mcp__<服务器 id>__<工具名>}。 */
final class McpTool implements Tool {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(60);

    private final McpClient client;
    private final String serverId;
    private final String remoteName;
    private final String description;
    private final String parameters;

    McpTool(McpClient client, String serverId, JsonNode definition) {
        this.client = client;
        this.serverId = serverId;
        this.remoteName = definition.path("name").asText();
        this.description = definition.path("description").asText("");
        JsonNode schema = definition.path("inputSchema");
        this.parameters = schema.isObject() ? schema.toString() : "{\"type\":\"object\",\"properties\":{}}";
    }

    static String localName(String serverId, String remoteName) {
        return "mcp__" + serverId + "__" + remoteName;
    }

    @Override
    public String name() {
        return localName(serverId, remoteName);
    }

    @Override
    public String description() {
        return "[MCP " + serverId + "] " + description;
    }

    @Override
    public String parameters() {
        return parameters;
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception {
        if (!client.alive()) {
            return ToolResult.error("MCP 服务器 " + serverId + " 已经退出，请在面板里重新连接");
        }
        JsonNode result = client.callTool(remoteName, MAPPER.readTree(arguments.raw()), CALL_TIMEOUT);
        List<String> parts = new ArrayList<>();
        for (JsonNode content : result.path("content")) {
            parts.add(content.path("type").asText().equals("text") ? content.path("text").asText() : content.toString());
        }
        String text = parts.isEmpty() ? "（没有返回内容）" : String.join("\n", parts);
        return result.path("isError").asBoolean(false) ? ToolResult.error(text) : ToolResult.ok(text);
    }
}
