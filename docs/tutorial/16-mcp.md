# 16 MCP：接入外部工具

## 本章目标

**MCP**（Model Context Protocol）是一个开放协议，让 AI 应用以统一的方式接入外部工具：GitHub、文件系统、数据库、浏览器……社区里已经有大量现成的 MCP 服务器。实现一个 MCP 客户端，LiHarness 就能直接使用它们，而不需要为每一个服务单独写插件。

这一章实现最常用的 **stdio 传输**：MCP 服务器是一个子进程，通过标准输入输出交换 JSON-RPC 消息。

做完之后：打开右侧观测面板的"MCP"，输入框留空直接点"连接"（会启动应用自带的一个用 Python 写的演示服务器），面板显示"已连接"和它提供的两个工具；"工具箱"里出现 `mcp__mock-mcp-server__search_docs` 和 `mcp__mock-mcp-server__translate`；让真实模型"用 translate 把'你好'翻译成英文"，它会调用这个 MCP 工具。

## 背景知识：MCP 的 stdio 传输

客户端启动服务器进程，之后双方每一行写一条 JSON-RPC 2.0 消息：

```
→ {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"liharness","version":"0.1.0"}}}
← {"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05","serverInfo":{"name":"liharness-mock"},"capabilities":{"tools":{}}}}
→ {"jsonrpc":"2.0","method":"notifications/initialized"}
→ {"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}
← {"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"translate","description":"…","inputSchema":{…}}]}}
→ {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"translate","arguments":{"text":"你好"}}}
← {"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"hello"}],"isError":false}}
```

- **请求**有 `id`，对方必须回一条同样 `id` 的**响应**（`result` 或 `error`）；
- **通知**没有 `id`，不需要回复；
- 先握手（`initialize` + `notifications/initialized`），再列出工具（`tools/list`），之后就可以调用（`tools/call`）；
- 工具的 `inputSchema` 就是 JSON Schema，和我们 `Tool.parameters()` 的格式一样；
- 工具结果是一个 `content` 数组（文本、图片等），`isError` 表示工具执行失败。

## 设计

### MCP 工具就是普通的工具

MCP 插件为每台服务器上的每个工具创建一个 `McpTool`，注册到 `TOOL` 扩展点。对内核和 Agent 来说，它和 `get_time` 没有任何区别：

- 同样出现在发给模型的工具列表里；
- 同样经过拦截器链（工具守卫、禁用开关都对它生效）；
- 同样记录在会话日志里、显示为工具卡片。

名字是 `mcp__<服务器 id>__<工具名>`：不同服务器可能有同名工具，加上前缀避免冲突，也让模型和用户一眼看出它来自哪台服务器。

### 请求和响应的配对

stdio 是一条双向的字节流，多个请求可能同时在途（两个会话同时调用同一台服务器的工具）。怎么把响应交给正确的等待者？

- 每个请求分配一个递增的 `id`，放一个 `CompletableFuture` 进 `pending` 表；
- 一个**专门的读线程**不停地读服务器的输出，每读到一条响应，按 `id` 找到对应的 future 并完成它；
- 发起请求的线程在 future 上 `get(超时)` 等待；
- 写入加锁，保证两条消息不会交错写在同一行。

这和[第 11 章](11-guardrails.md)的审批是同一个模式：一个线程等待，另一个线程完成。

### 每台服务器独立，失败不连累别人

插件启动时逐台连接配置里的服务器。**一台连接失败（命令写错、服务器崩溃、握手超时），只记录它的错误**，其他服务器照常可用，插件本身也不会进入 `FAILED`。观测面板为每台服务器显示连接状态、错误原因和它提供的工具。

插件停用（或配置变化重新加载）时，`onDispose` 关闭所有服务器进程：先礼貌地 `destroy`，2 秒内不退出就强制结束。

### 配置与密钥

```yaml
plugins:
  mcp:
    servers:
      - id: github
        command: npx -y @modelcontextprotocol/server-github
        env:
          GITHUB_PERSONAL_ACCESS_TOKEN: ${credential:mcp.github}
```

`env` 里的值可以用[第 06 章](06-settings.md)的占位符引用凭据文件或环境变量，`resolve` 在启动服务器时才替换。密钥不会出现在 `settings.yaml` 里。

## 跟着写

### 1. `McpSettings`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mcp/McpSettings.java
package com.pubbge.liharness.plugins.mcp;

import java.util.List;
import java.util.Map;

/**
 * mcp 插件的配置，对应 settings.yaml 中的 {@code plugins.mcp}。
 *
 * <pre>
 * plugins:
 *   mcp:
 *     servers:
 *       - id: github
 *         command: npx -y @modelcontextprotocol/server-github
 *         env:
 *           GITHUB_PERSONAL_ACCESS_TOKEN: ${credential:mcp.github}
 * </pre>
 */
public record McpSettings(List<Server> servers) {

    public McpSettings {
        servers = servers == null ? List.of() : List.copyOf(servers);
    }

    /**
     * @param id      工具名前缀的一部分：{@code mcp__<id>__<工具名>}
     * @param command 启动命令；args 为空时按空白拆分 command
     * @param env     额外的环境变量，值中可以使用 {@code ${credential:...}} 和 {@code ${env:...}}
     * @param cwd     工作目录，为空时是用户主目录
     */
    public record Server(String id, String command, List<String> args, Map<String, String> env, String cwd) {

        public Server {
            args = args == null ? List.of() : List.copyOf(args);
            env = env == null ? Map.of() : Map.copyOf(env);
        }
    }
}
```

### 2. `McpClient`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mcp/McpClient.java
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
```

- **`start`**：启动进程（标准错误丢弃，有些服务器会往里打很多日志；如果不读也不丢弃，缓冲区满了进程会卡住），然后握手。握手失败时关闭进程再抛出，不留孤儿进程。
- **`request`**：分配 id、登记 future、发送、等待。`finally` 里从 `pending` 移除，超时的请求不会一直留在表里。
- **`readLoop`**：只处理带 `id` 且带 `result` 或 `error` 的消息（响应），服务器发来的通知和其他输出忽略。进程退出时流结束，所有还在等待的请求以"MCP 服务器已退出"失败，等待者不会一直挂着。
- 读线程是守护线程，名字 `liharness-mcp-reader`。
- 所有失败都用 `IOException` 表示，插件和工具统一处理。

### 3. `McpTool`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mcp/McpTool.java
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
```

- 说明前面加上 `[MCP 服务器 id]`，模型能知道工具的来源。
- 调用前检查进程是否还活着，死了就提示用户重新连接，而不是等 60 秒超时。
- 参数直接把模型给的原始 JSON 转发给服务器：服务器有自己的 Schema 校验。
- 结果把 `content` 里的文本拼起来；非文本内容（图片等）原样转成 JSON 字符串。`isError` 映射为错误结果。

### 4. `McpPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mcp/McpPlugin.java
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
    private static final Duration STARTUP_TIMEOUT = Duration.ofSeconds(20);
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
```

- **`installDemo`**：把随应用发布的演示服务器脚本写到插件数据目录，面板数据里的 `demoCommand` 就是启动它的完整命令：界面上输入框留空点"连接"时就用它。每次都覆盖，保证和当前版本一致。
- **`connect`**：每台服务器一个 try，失败只影响自己的状态。成功时登记 `onDispose(client::close)`，再把每个工具注册到扩展点。
- **`command`**：没有 `args` 时按空白拆分 `command`，方便在界面上填一整行命令；有 `args` 时 `command` 是程序名，参数原样使用（参数里有空格时用这种写法）。
- **`cwd`**：服务器的工作目录，默认用户主目录。

把参考答案里的演示服务器脚本取出来：

```bash
git checkout dev-testing-1203 -- backend/liharness-plugins/src/main/resources/com/pubbge/liharness/plugins/mcp/mock-mcp-server.py
```

可以读一读：不到 100 行的 Python，就是一个完整的 MCP 服务器。

### 5. `BuiltinPlugins`

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
@@ -7,6 +7,7 @@
 import com.pubbge.liharness.plugins.filesystem.FilesystemPlugin;
 import com.pubbge.liharness.plugins.guardrails.GuardrailsPlugin;
 import com.pubbge.liharness.plugins.jsonlstore.JsonlStorePlugin;
+import com.pubbge.liharness.plugins.mcp.McpPlugin;
 import com.pubbge.liharness.plugins.memory.MemoryPlugin;
 import com.pubbge.liharness.plugins.mock.MockPlugin;
 import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
@@ -42,6 +43,7 @@
             new TodoPlugin(),
             new SubagentPlugin(),
             new SkillsPlugin(),
+            new McpPlugin(),
             new CompactionPlugin(),
             new BasePromptPlugin(),
             new AgentLoopPlugin());
```

### 6. `ControlController`

加上添加和删除 MCP 服务器的接口：

```diff
--- a/backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ControlController.java
+++ b/backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ControlController.java
@@ -3,6 +3,7 @@
 import com.pubbge.liharness.kernel.ExtensionPoints;
 import com.pubbge.liharness.observe.Inspector;
 import com.pubbge.liharness.plugins.guardrails.GuardrailsPlugin;
+import com.pubbge.liharness.plugins.mcp.McpPlugin;
 import com.pubbge.liharness.runtime.Harness;
 import com.pubbge.liharness.runtime.kernel.PluginStatus;
 import com.pubbge.liharness.tool.ToolApprovals;
@@ -15,6 +16,7 @@
 import java.util.Map;
 import java.util.Set;
 import org.springframework.http.ResponseEntity;
+import org.springframework.web.bind.annotation.DeleteMapping;
 import org.springframework.web.bind.annotation.GetMapping;
 import org.springframework.web.bind.annotation.PathVariable;
 import org.springframework.web.bind.annotation.PostMapping;
@@ -23,7 +25,7 @@
 import org.springframework.web.bind.annotation.RequestParam;
 import org.springframework.web.bind.annotation.RestController;
 
-/** 观测面板与各种开关：面板状态、插件、Agent、工具禁用、人工审批。 */
+/** 观测面板与各种开关：面板状态、插件、Agent、工具禁用、人工审批、MCP 服务器。 */
 @RestController
 class ControlController {
 
@@ -100,6 +102,46 @@
             ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
     }
 
+    /** 添加或替换一台 MCP 服务器，随后插件重新连接全部服务器。 */
+    @PutMapping("/api/mcp/servers/{id}")
+    ResponseEntity<Void> saveMcpServer(@PathVariable String id, @RequestBody McpServer request) {
+        if (!id.matches("[A-Za-z0-9_-]+")) {
+            throw new BadRequestException("服务器 id 只能包含字母、数字、短横线和下划线");
+        }
+        if (request.command() == null || request.command().isBlank()) {
+            throw new BadRequestException("请填写启动命令");
+        }
+        editor.update(McpPlugin.ID, config -> {
+            List<Map<String, Object>> servers = servers(config);
+            servers.removeIf(s -> id.equals(s.get("id")));
+            Map<String, Object> server = new LinkedHashMap<>();
+            server.put("id", id);
+            server.put("command", request.command().strip());
+            servers.add(server);
+            config.put("servers", servers);
+        });
+        return ResponseEntity.noContent().build();
+    }
+
+    @DeleteMapping("/api/mcp/servers/{id}")
+    ResponseEntity<Void> deleteMcpServer(@PathVariable String id) {
+        editor.update(McpPlugin.ID, config -> {
+            List<Map<String, Object>> servers = servers(config);
+            servers.removeIf(s -> id.equals(s.get("id")));
+            config.put("servers", servers);
+        });
+        return ResponseEntity.noContent().build();
+    }
+
+    @SuppressWarnings("unchecked")
+    private static List<Map<String, Object>> servers(Map<String, Object> config) {
+        List<Map<String, Object>> servers = new ArrayList<>();
+        if (config.get("servers") instanceof Collection<?> items) {
+            items.stream().filter(Map.class::isInstance).forEach(item -> servers.add(new LinkedHashMap<>((Map<String, Object>) item)));
+        }
+        return servers;
+    }
+
     private static List<String> strings(Object value) {
         return value instanceof Collection<?> items ? items.stream().map(String::valueOf).toList() : List.of();
     }
@@ -119,4 +161,7 @@
 
     record Decision(boolean approved, boolean trustSession) {
     }
+
+    record McpServer(String command) {
+    }
 }
```

修改的是 `plugins.mcp.servers`，通过 `PluginConfigEditor` 写入后插件重新加载，所有服务器重新连接。

## 前端改动

无。

## 验证

1. 打开右侧观测面板的"MCP"，输入框留空点"连接"（需要本机有 `python3`）。前端从命令里取出脚本名作为服务器 id（`mock-mcp-server`），面板显示 `liharness-mock` 已连接，提供 `mcp__mock-mcp-server__search_docs` 和 `mcp__mock-mcp-server__translate`。
2. `settings.yaml` 里多了 `plugins.mcp.servers`。
3. "工具箱"面板里出现两个 MCP 工具，可以单独禁用。
4. 用真实模型说"用 translate 工具把'你好'翻译成英文"，工具卡片显示调用了 `mcp__mock-mcp-server__translate`，结果是 `hello`。
5. 再连接一台命令写错的服务器（比如 `python3 /tmp/不存在.py`），面板上它显示错误原因，演示服务器不受影响。
6. 停用 `mcp` 插件，`ps aux | grep mock-mcp-server` 看不到进程了。

接入真实的 MCP 服务器，比如官方的文件系统服务器（需要 Node.js）：

```yaml
plugins:
  mcp:
    servers:
      - id: fs
        command: npx -y @modelcontextprotocol/server-filesystem /tmp/ws
```

## 常见问题

**面板显示"initialize 超时（20 秒）"。** 用 `npx` 启动的服务器第一次要下载包，可能比较慢；先在终端里手动运行一次那条命令，确认能启动。

**桌面应用里找不到 `npx` / `python3`。** 从访达启动的应用拿不到终端里的 `PATH`。在配置里写程序的完整路径（`which npx` 查看）。

## 小结

MCP 服务器上的工具被桥接成普通的工具，复用了工具管线、护栏、事件、界面的全部能力。一个基于 stdio 的 JSON-RPC 客户端，核心就是"按 id 配对请求和响应"。

到这里，后端的主代码已经和参考答案一致了。最后一章把测试补上，并对照参考答案做一次全面的检查。→ [第 17 章](17-testing.md)。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[15 多 Agent：角色文件、委派与组合](15-agents.md) · 下一章：[17 测试与收尾](17-testing.md)
<!-- nav:end -->
