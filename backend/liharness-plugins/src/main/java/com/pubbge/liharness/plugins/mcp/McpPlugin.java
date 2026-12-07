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
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 连接配置中的 MCP 服务器，把它们的工具桥接进来。支持本机进程（stdio）和远程服务器（Streamable HTTP、旧版 SSE）。
 * 每台服务器单独连接：一台失败只影响它自己，失败原因显示在面板上。插件停用时断开全部连接。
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
        try {
            McpSettings.Transport kind = server.transport();
            status.put("transport", kind.id());
            status.put("command", describe(server, kind));
            McpClient client = McpClient.connect(transport(server, kind, context.config()), STARTUP_TIMEOUT);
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
        } catch (IOException | ConfigurationException | IllegalArgumentException | IllegalStateException e) {
            status.putIfAbsent("transport", server.type() == null ? "" : server.type());
            status.putIfAbsent("command", server.url() != null ? server.url() : String.valueOf(server.command()));
            status.put("connected", false);
            status.put("error", e.getMessage());
            status.put("tools", List.of());
        }
        return status;
    }

    private static McpTransport transport(McpSettings.Server server, McpSettings.Transport kind, PluginConfig config) {
        return switch (kind) {
            case STDIO -> new StdioTransport(command(server), resolveAll(server.env(), config), cwd(server));
            case HTTP -> new StreamableHttpTransport(url(server), resolveAll(server.headers(), config));
            case SSE -> new SseTransport(url(server), resolveAll(server.headers(), config));
        };
    }

    /** 面板上显示的连接信息：本机进程显示命令，远程服务器显示 URL。 */
    private static String describe(McpSettings.Server server, McpSettings.Transport kind) {
        if (kind != McpSettings.Transport.STDIO) {
            return server.url() == null ? "" : server.url();
        }
        return server.command() + (server.args().isEmpty() ? "" : " " + String.join(" ", server.args()));
    }

    private static URI url(McpSettings.Server server) {
        if (server.url() == null || server.url().isBlank()) {
            throw new ConfigurationException("MCP 服务器 " + server.id() + " 没有填写 URL");
        }
        try {
            URI uri = new URI(server.url().strip());
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
                throw new ConfigurationException("MCP 服务器 " + server.id() + " 的 URL 必须以 http:// 或 https:// 开头");
            }
            return uri;
        } catch (URISyntaxException e) {
            throw new ConfigurationException("MCP 服务器 " + server.id() + " 的 URL 格式不对：" + e.getMessage());
        }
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

    /** 替换环境变量、请求头里的 {@code ${credential:...}} 占位符。 */
    private static Map<String, String> resolveAll(Map<String, String> values, PluginConfig config) {
        Map<String, String> resolved = new LinkedHashMap<>();
        values.forEach((key, value) -> resolved.put(key, config.resolve(value)));
        return resolved;
    }

    private static Path cwd(McpSettings.Server server) {
        String dir = server.cwd() == null || server.cwd().isBlank() ? System.getProperty("user.home") : server.cwd();
        return Path.of(dir.startsWith("~/") ? System.getProperty("user.home") + dir.substring(1) : dir);
    }
}
