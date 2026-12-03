package com.pubbge.liharness.plugins.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginConfig;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 连接配置中的 MCP 服务器，把它们的工具桥接进来。每台服务器单独连接：一台失败只影响它自己，
 * 失败原因显示在面板上。插件停用时关闭所有服务器进程。
 *
 * <p>数据目录里放有一个演示用的服务器脚本，面板数据中的 {@code demoCommand} 是启动它的完整命令。
 */
public final class McpPlugin implements Plugin {

    public static final String ID = "mcp";
    /** 启动并列出工具的上限。npx、uvx 首次运行要下载服务器的包，留得比较宽。 */
    private static final Duration STARTUP_TIMEOUT = Duration.ofSeconds(60);
    private static final String DEMO_SCRIPT = "mock-mcp-server.py";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "连接 MCP 服务器，使用它们提供的工具";
    }

    @Override
    public void apply(PluginContext context) {
        McpSettings settings = context.config().bind(McpSettings.class);
        String demoCommand = "python3 " + installDemo(context.dataDirectory());
        List<Map<String, Object>> statuses = new ArrayList<>();
        for (McpSettings.Server server : settings.servers()) {
            statuses.add(connect(server, context));
        }
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "mcp";
            }

            @Override
            public Object inspect(String sessionId) {
                return Map.of("servers", statuses, "demoCommand", demoCommand);
            }
        });
    }

    private static Map<String, Object> connect(McpSettings.Server server, PluginContext context) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("id", server.id());
        status.put("command", server.command() + (server.args().isEmpty() ? "" : " " + String.join(" ", server.args())));
        try {
            McpClient client = McpClient.start(command(server), environment(server, context.config()), cwd(server),
                STARTUP_TIMEOUT);
            context.onDispose(client::close);
            List<String> tools = new ArrayList<>();
            for (JsonNode definition : client.listTools(STARTUP_TIMEOUT)) {
                McpTool tool = new McpTool(client, server.id(), definition);
                context.register(ExtensionPoints.TOOL, tool);
                tools.add(tool.name());
            }
            status.put("connected", true);
            status.put("serverName", client.serverName());
            status.put("tools", tools);
        } catch (IOException | ConfigurationException | IllegalStateException e) {
            status.put("connected", false);
            status.put("error", e.getMessage());
            status.put("tools", List.of());
        }
        return status;
    }

    /** 把演示服务器脚本放进数据目录，返回它的路径。已存在时覆盖，保证与当前版本一致。 */
    private static Path installDemo(Path directory) {
        Path target = directory.resolve(DEMO_SCRIPT);
        try (InputStream in = McpPlugin.class.getResourceAsStream(DEMO_SCRIPT)) {
            if (in != null) {
                Files.write(target, in.readAllBytes());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("无法写入演示 MCP 服务器脚本 " + target, e);
        }
        return target;
    }

    private static List<String> command(McpSettings.Server server) {
        if (server.command() == null || server.command().isBlank()) {
            throw new ConfigurationException("MCP 服务器 " + server.id() + " 没有填写启动命令");
        }
        List<String> command = new ArrayList<>();
        if (server.args().isEmpty()) {
            command.addAll(List.of(server.command().strip().split("\\s+")));
        } else {
            command.add(server.command().strip());
            command.addAll(server.args());
        }
        return command;
    }

    private static Map<String, String> environment(McpSettings.Server server, PluginConfig config) {
        Map<String, String> env = new LinkedHashMap<>();
        server.env().forEach((key, value) -> env.put(key, config.resolve(value)));
        return env;
    }

    private static Path cwd(McpSettings.Server server) {
        String dir = server.cwd() == null || server.cwd().isBlank() ? System.getProperty("user.home") : server.cwd();
        return Path.of(dir.startsWith("~/") ? System.getProperty("user.home") + dir.substring(1) : dir);
    }
}
