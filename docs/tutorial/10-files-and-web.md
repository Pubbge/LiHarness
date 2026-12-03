# 10 文件、网页工具与工作区

## 本章目标

让 Agent 能真正干活：读写本地文件、搜索代码、抓取网页。新增 6 个工具：

| 工具 | 作用 |
|---|---|
| `fs_read` | 读取文本文件，带行号，支持分段 |
| `fs_write` | 写入文件（不存在时创建，父目录自动创建） |
| `fs_edit` | 精确替换文件中的一段文本 |
| `fs_glob` | 按文件名模式查找文件 |
| `fs_grep` | 按正则表达式搜索文件内容 |
| `web_fetch` | 抓取网页，提取正文 |

同时引入**工作区**：文件工具只能访问工作区里的文件，越界的路径一律拒绝。

做完之后：问"工作区里有哪些 markdown 文件？""读一下 README 的前 20 行""在 notes.txt 末尾加一行 TODO"，Agent 会调用相应的工具完成。让它读 `../` 之外的文件或者 `/etc/passwd`，工具返回"不在工作区内"。

## 设计

### 工作区

工作区是一个目录，Agent 的文件操作都限制在里面。它由启动参数 `liharness.workspace` 指定，默认是用户主目录。

为什么需要这个限制？Agent 的行为由模型决定，而模型可能出错，也可能被网页内容、文件内容里的"指令"误导（这叫**提示词注入**）。一个能读写任意文件的 Agent，可能把 `~/.ssh/id_rsa` 的内容发到网上，或者改坏系统文件。工作区是一道**由程序保证、不依赖模型自觉**的边界。

工作区由内核持有（`Harness.workspace()`），通过 `AgentRun.workspace()` 和 `ToolContext.workspace()` 传给 Agent 和工具。

### 路径检查要考虑的情况

"路径在不在工作区里"看起来只要 `path.startsWith(workspace)`，但实际上有很多绕过的方式：

| 输入 | 绕过方式 | 对策 |
|---|---|---|
| `../outside/secret.txt` | 相对路径向上跳出 | `normalize()` 消去 `..` 后再比较 |
| `/etc/passwd` | 绝对路径 | `resolve` 一个绝对路径会得到它本身，比较时就会失败 |
| `link/secret.txt`，其中 `link` 是指向工作区外的符号链接 | 符号链接 | 用 `toRealPath()` 解析出真实路径后再比较 |
| `new/dir/file.txt`，文件还不存在 | 不存在的路径不能 `toRealPath()` | 找到最近的**已存在的**祖先目录，解析它的真实路径，再拼上剩余部分 |
| `~/notes.md` | 模型经常这样写 | 展开成主目录，然后照样检查 |

`WorkspacePaths.resolve` 把这些情况都处理了，所有文件工具都通过它解析路径。

### 给模型用的工具要怎么设计

文件工具是给模型用的，设计时要考虑模型的特点：

- **输出要有上限。** 读一个几 MB 的日志文件，结果直接塞进上下文，一次就把上下文撑爆，后面的每一步都要带着它，既贵又慢。所以 `fs_read` 默认只读 200 行、最多 2 万字符，提示模型用 `offset` 和 `limit` 分段读；`fs_grep` 最多返回 30 条，`fs_glob` 最多 50 条，超出时告诉模型"请缩小范围"。
- **读文件带行号。** 模型引用代码、做修改时需要位置信息。
- **改文件用"精确替换"而不是"整个重写"。** 让模型重写整个文件，它可能不小心删掉别的内容，也浪费输出 token。`fs_edit` 要求 `old_string` 在文件中**唯一出现**，否则报错让模型提供更多上下文——这保证了改的就是模型想改的那一处。
- **跳过噪音目录。** 搜索时跳过 `.git`、`node_modules`、`target` 等，否则结果全是依赖库里的文件。
- **错误信息要能指导下一步。** "文件中没有找到 old_string，请先用 fs_read 确认原文（注意空格和缩进）"。

### 网页抓取

`web_fetch` 用 `HttpClient` 下载网页，HTML 只保留正文：先去掉 `<script>`、`<style>`、注释，再把块级标签换成换行，最后去掉所有标签、合并空白。结果最多 8000 字符。只允许 http 和 https。

这是一个很简化的实现（用正则处理 HTML 有很多边界情况），但对"看一眼网页说了什么"足够了。

## 跟着写

### 1. 工作区一路传下去

#### `ServerProperties` 与 `application.yaml`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/ServerProperties.java
package com.pubbge.liharness.server;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 启动参数，前缀 {@code liharness}。由桌面外壳通过命令行或环境变量传入。
 *
 * @param dataDir   配置与数据目录，存放 settings.yaml、凭据和会话
 * @param workspace 工具可以访问的工作区
 * @param token     访问令牌；为空时拒绝全部 API 请求
 * @param parentPid 桌面外壳的进程号；设置后外壳退出时本进程随之退出
 */
@ConfigurationProperties("liharness")
public record ServerProperties(Path dataDir, Path workspace, String token, Long parentPid) {
}
```

`application.yaml` 的 `liharness:` 下加一行：

```yaml
  workspace: ${user.home}
```

#### `HarnessConfiguration`

```diff
--- a/backend/liharness-server/src/main/java/com/pubbge/liharness/server/HarnessConfiguration.java
+++ b/backend/liharness-server/src/main/java/com/pubbge/liharness/server/HarnessConfiguration.java
@@ -15,6 +15,7 @@
     Harness harness(ServerProperties properties) {
         return Harness.builder()
             .home(properties.dataDir())
+            .workspace(properties.workspace())
             .plugins(BuiltinPlugins.all())
             .start();
     }
```

#### `Harness`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
@@ -39,6 +39,7 @@
  */
 public final class Harness implements AutoCloseable {
 
+    private final Path workspace;
     private final SettingsFile settings;
     private final CredentialsFile credentials;
     private final EventBus events;
@@ -50,6 +51,7 @@
     private final TurnRunner turns;
 
     private Harness(Builder builder) {
+        this.workspace = builder.workspace;
         this.settings = new SettingsFile(builder.home.resolve("settings.yaml"));
         this.credentials = new CredentialsFile(builder.home.resolve(".credentials.yaml"));
         this.events = new EventBus();
@@ -58,7 +60,7 @@
         this.sessions = new EventSourcedSessions(services, events, Clock.systemUTC());
         this.models = new ProviderModelCatalog(extensions.extensions(ExtensionPoints.MODEL_PROVIDER), settings);
         this.turns = new TurnRunner(sessions, extensions.extensions(ExtensionPoints.AGENT),
-            Executors.newCachedThreadPool(new TurnThreads()));
+            Executors.newCachedThreadPool(new TurnThreads()), workspace);
         this.plugins = new PluginHost(extensions, services, events, settings, credentials,
             builder.home.resolve("plugins"));
 
@@ -71,6 +73,10 @@
 
     public static Builder builder() {
         return new Builder();
+    }
+
+    public Path workspace() {
+        return workspace;
     }
 
     public SettingsFile settings() {
@@ -125,6 +131,7 @@
     public static final class Builder {
 
         private Path home;
+        private Path workspace;
         private final List<Plugin> plugins = new ArrayList<>();
 
         private Builder() {
@@ -136,6 +143,11 @@
             return this;
         }
 
+        public Builder workspace(Path workspace) {
+            this.workspace = workspace;
+            return this;
+        }
+
         /** 按给定顺序安装。 */
         public Builder plugins(List<? extends Plugin> plugins) {
             this.plugins.addAll(plugins);
@@ -144,6 +156,7 @@
 
         public Harness start() {
             Objects.requireNonNull(home, "home");
+            Objects.requireNonNull(workspace, "workspace");
             return new Harness(this);
         }
     }
```

#### `TurnRunner`、`TurnExecution`、`SessionAgentRun`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnRunner.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnRunner.java
@@ -6,6 +6,7 @@
 import com.pubbge.liharness.session.Session;
 import com.pubbge.liharness.session.Sessions;
 import com.pubbge.liharness.session.TurnOutcome;
+import java.nio.file.Path;
 import java.util.Map;
 import java.util.Optional;
 import java.util.UUID;
@@ -28,11 +29,11 @@
     private final Map<String, RunningTurn> byTurn = new ConcurrentHashMap<>();
     private final Map<String, RunningTurn> bySession = new ConcurrentHashMap<>();
 
-    public TurnRunner(Sessions sessions, Extensions<Agent> agents, ExecutorService executor) {
+    public TurnRunner(Sessions sessions, Extensions<Agent> agents, ExecutorService executor, Path workspace) {
         this.sessions = sessions;
         this.agents = agents;
         this.executor = executor;
-        this.execution = new TurnExecution();
+        this.execution = new TurnExecution(workspace);
     }
 
     /**
```

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnExecution.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnExecution.java
@@ -9,6 +9,7 @@
 import com.pubbge.liharness.session.SessionEvent;
 import com.pubbge.liharness.session.TurnOutcome;
 import java.lang.System.Logger.Level;
+import java.nio.file.Path;
 
 /**
  * 在一个会话里执行一个回合：追加回合开始与用户输入 → 运行 Agent → 追加回合结束。
@@ -23,12 +24,18 @@
     record Result(TurnOutcome outcome, String text, String error) {
     }
 
+    final Path workspace;
+
+    TurnExecution(Path workspace) {
+        this.workspace = workspace;
+    }
+
     Result execute(Session session, Agent agent, String turnId, String input, CancellationToken cancel) {
         long start = session.append(new SessionEvent.TurnStarted(turnId, agent.name()), agent.name()).sequence();
         session.append(new SessionEvent.UserMessage(input), null);
         TurnOutcome outcome;
         String error;
-        SessionAgentRun run = new SessionAgentRun(turnId, session, input, cancel);
+        SessionAgentRun run = new SessionAgentRun(this, turnId, session, input, cancel);
         try {
             cancel.throwIfCancelled();
             agent.run(run);
```

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/SessionAgentRun.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/SessionAgentRun.java
@@ -4,10 +4,12 @@
 import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.session.Session;
 import com.pubbge.liharness.session.TurnOutcome;
+import java.nio.file.Path;
 
 /** 绑定到一个会话的 {@link AgentRun}。 */
 final class SessionAgentRun implements AgentRun {
 
+    private final TurnExecution execution;
     private final String turnId;
     private final Session session;
     private final String input;
@@ -15,7 +17,8 @@
     private TurnOutcome outcome = TurnOutcome.COMPLETED;
     private String reason;
 
-    SessionAgentRun(String turnId, Session session, String input, CancellationToken cancel) {
+    SessionAgentRun(TurnExecution execution, String turnId, Session session, String input, CancellationToken cancel) {
+        this.execution = execution;
         this.turnId = turnId;
         this.session = session;
         this.input = input;
@@ -38,6 +41,11 @@
     }
 
     @Override
+    public Path workspace() {
+        return execution.workspace;
+    }
+
+    @Override
     public CancellationToken cancel() {
         return cancel;
     }
```

`SessionAgentRun` 现在持有 `TurnExecution` 的引用，从它那里拿工作区。[第 15 章](15-agents.md)委派子 Agent 时，它还要通过 `TurnExecution` 执行子回合。

#### `AgentRun` 与 `ToolContext`

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/agent/AgentRun.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/agent/AgentRun.java
@@ -3,6 +3,7 @@
 import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.session.Session;
 import com.pubbge.liharness.session.TurnOutcome;
+import java.nio.file.Path;
 
 /** 一次 Agent 运行的上下文，由内核创建。 */
 public interface AgentRun {
@@ -14,6 +15,8 @@
 
     String input();
 
+    Path workspace();
+
     CancellationToken cancel();
 
     /**
```

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolContext.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolContext.java
@@ -2,6 +2,7 @@
 
 import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.session.Session;
+import java.nio.file.Path;
 
 /** 一次工具调用的运行环境。 */
 public interface ToolContext {
@@ -14,6 +15,9 @@
     /** 这次工具调用的 id，对应模型给出的 {@code ToolCall#id()}。 */
     String callId();
 
+    /** 当前工作区。文件类工具把相对路径解析到这里，且不得访问它之外的路径。 */
+    Path workspace();
+
     CancellationToken cancel();
 
     /** 报告进度，界面上会实时显示。耗时较长的工具应当定期调用。 */
```

#### `AgentLoop`

`LoopToolContext` 加上 `workspace()`：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
@@ -22,6 +22,7 @@
 import com.pubbge.liharness.tool.ToolFilter;
 import com.pubbge.liharness.tool.ToolInvoker;
 import com.pubbge.liharness.tool.ToolResult;
+import java.nio.file.Path;
 import java.time.Duration;
 import java.util.List;
 
@@ -149,6 +150,11 @@
         }
 
         @Override
+        public Path workspace() {
+            return run.workspace();
+        }
+
+        @Override
         public CancellationToken cancel() {
             return run.cancel();
         }
```

### 2. `filesystem` 插件

#### `WorkspacePaths`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/filesystem/WorkspacePaths.java
package com.pubbge.liharness.plugins.filesystem;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** 把工具参数里的路径解析成工作区内的绝对路径，并提供遍历时要跳过的目录。 */
final class WorkspacePaths {

    /** 遍历时跳过的目录：版本库元数据、依赖和构建产物，搜索它们只会产生噪音。 */
    static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", "node_modules", "target", "build", "dist", ".idea", ".gradle");

    private WorkspacePaths() {
    }

    /**
     * 相对路径基于工作区；{@code ~} 展开为用户主目录。解析符号链接后仍须位于工作区内。
     *
     * @throws IllegalArgumentException 路径在工作区之外
     */
    static Path resolve(Path workspace, String path) {
        String expanded = path.strip();
        if (expanded.equals("~") || expanded.startsWith("~/")) {
            expanded = System.getProperty("user.home") + expanded.substring(1);
        }
        Path root = real(workspace.toAbsolutePath().normalize());
        Path target = root.resolve(expanded).normalize();
        Path existing = target;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        Path checked = existing == null ? target : real(existing).resolve(existing.relativize(target)).normalize();
        if (!checked.startsWith(root)) {
            throw new IllegalArgumentException("路径 " + path + " 不在工作区 " + root + " 内");
        }
        return checked;
    }

    /** 相对工作区的显示路径。 */
    static String display(Path workspace, Path file) {
        Path root = real(workspace.toAbsolutePath().normalize());
        return file.startsWith(root) ? root.relativize(file).toString() : file.toString();
    }

    private static Path real(Path path) {
        try {
            return Files.exists(path) ? path.toRealPath() : path;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
```

对照上面的表格看 `resolve`：

1. 展开 `~`；
2. 工作区本身也要取真实路径（工作区可能就在一个符号链接下面，比如 macOS 的 `/tmp` 实际是 `/private/tmp`）；
3. 拼接、规范化；
4. 从目标往上找最近的已存在的祖先，取它的真实路径，再拼回剩余部分；
5. 检查结果是否以工作区开头。

越界时抛 `IllegalArgumentException`，`ToolPipeline` 会把它转成"参数错误：路径 … 不在工作区 … 内"交给模型。

`Path.startsWith` 是按**路径段**比较的，不是按字符串前缀：`/home/user2` 不以 `/home/user` 开头。用字符串的 `startsWith` 就会出这个错。

#### `ReadFileTool`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/filesystem/ReadFileTool.java
package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** 按行读取文本文件，每行带行号，便于之后用 fs_edit 精确修改。 */
final class ReadFileTool implements Tool {

    private static final int DEFAULT_LIMIT = 200;
    private static final int MAX_CHARS = 20_000;

    @Override
    public String name() {
        return "fs_read";
    }

    @Override
    public String description() {
        return "读取文本文件，返回带行号的内容。大文件用 offset 和 limit 分段读取。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "path":{"type":"string","description":"文件路径，相对路径基于工作区"},
              "offset":{"type":"integer","description":"起始行号，从 1 开始，默认 1"},
              "limit":{"type":"integer","description":"读取的行数，默认 200"}},
             "required":["path"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path file = WorkspacePaths.resolve(context.workspace(), arguments.string("path"));
        if (!Files.isRegularFile(file)) {
            return ToolResult.error("文件不存在：" + arguments.string("path"));
        }
        byte[] bytes = Files.readAllBytes(file);
        for (int i = 0; i < Math.min(bytes.length, 8000); i++) {
            if (bytes[i] == 0) {
                return ToolResult.error("这是二进制文件，不能按文本读取：" + arguments.string("path"));
            }
        }
        List<String> lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
        int offset = (int) Math.max(1, arguments.optionalInteger("offset").orElse(1L));
        int limit = (int) Math.max(1, arguments.optionalInteger("limit").orElse((long) DEFAULT_LIMIT));
        if (offset > lines.size() && !lines.isEmpty()) {
            return ToolResult.error("文件只有 " + lines.size() + " 行，offset 超出范围");
        }
        StringBuilder out = new StringBuilder();
        int end = Math.min(lines.size(), offset - 1 + limit);
        for (int i = offset - 1; i < end && out.length() < MAX_CHARS; i++) {
            out.append(i + 1).append('\t').append(lines.get(i)).append('\n');
        }
        if (end < lines.size()) {
            out.append("…（共 ").append(lines.size()).append(" 行，用 offset=").append(end + 1).append(" 继续读取）");
        }
        return ToolResult.ok(out.isEmpty() ? "（空文件）" : out.toString());
    }
}
```

- 先检查前 8000 个字节里有没有 0 字节：有就是二进制文件，直接拒绝，不把乱码塞进上下文。
- `offset` 从 1 开始（和行号一致，模型更容易理解）。
- 没读完时在结果末尾告诉模型"共多少行，用 offset=… 继续读取"，模型会照着做。

#### `WriteFileTool`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/filesystem/WriteFileTool.java
package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 整个文件覆盖写入，自动创建父目录。 */
final class WriteFileTool implements Tool {

    @Override
    public String name() {
        return "fs_write";
    }

    @Override
    public String description() {
        return "写入文件（整个文件覆盖，自动创建父目录）。修改已有文件请优先用 fs_edit，避免误覆盖。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "path":{"type":"string","description":"目标文件路径"},
              "content":{"type":"string","description":"完整的文件内容"}},
             "required":["path","content"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path file = WorkspacePaths.resolve(context.workspace(), arguments.string("path"));
        byte[] content = arguments.string("content").getBytes(StandardCharsets.UTF_8);
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.write(file, content);
        return ToolResult.ok("已写入 " + content.length + " 字节：" + WorkspacePaths.display(context.workspace(), file));
    }
}
```

#### `EditFileTool`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/filesystem/EditFileTool.java
package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 精确的文本替换。原文必须唯一匹配，否则拒绝执行，防止改错位置。 */
final class EditFileTool implements Tool {

    @Override
    public String name() {
        return "fs_edit";
    }

    @Override
    public String description() {
        return "精确替换文件中的一段文本。old_string 必须在文件中唯一出现（除非 replace_all=true），"
            + "出现 0 次或多次都会拒绝执行。修改已有文件优先用本工具。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "path":{"type":"string","description":"目标文件路径"},
              "old_string":{"type":"string","description":"要替换的原文，必须唯一"},
              "new_string":{"type":"string","description":"替换后的文本"},
              "replace_all":{"type":"boolean","description":"替换所有出现的位置，默认 false"}},
             "required":["path","old_string","new_string"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path file = WorkspacePaths.resolve(context.workspace(), arguments.string("path"));
        if (!Files.isRegularFile(file)) {
            return ToolResult.error("文件不存在：" + arguments.string("path"));
        }
        String oldText = arguments.string("old_string");
        if (oldText.isEmpty()) {
            return ToolResult.error("old_string 不能为空；新建文件请用 fs_write");
        }
        String content = Files.readString(file, StandardCharsets.UTF_8);
        int count = occurrences(content, oldText);
        boolean replaceAll = arguments.bool("replace_all", false);
        if (count == 0) {
            return ToolResult.error("文件中没有找到 old_string，请先用 fs_read 确认原文（注意空格和缩进）");
        }
        if (count > 1 && !replaceAll) {
            return ToolResult.error("old_string 在文件中出现了 " + count + " 次，请包含更多上下文使其唯一，或设置 replace_all=true");
        }
        String updated = replaceAll ? content.replace(oldText, arguments.string("new_string"))
            : content.replaceFirst(Pattern.quote(oldText),
                Matcher.quoteReplacement(arguments.string("new_string")));
        Files.writeString(file, updated, StandardCharsets.UTF_8);
        return ToolResult.ok("已替换 " + (replaceAll ? count : 1) + " 处：" + WorkspacePaths.display(context.workspace(), file));
    }

    private static int occurrences(String text, String part) {
        int count = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + part.length())) {
            count++;
        }
        return count;
    }
}
```

替换单处时用 `replaceFirst`，要注意两个转义：`Pattern.quote` 让 `old_string` 按字面匹配（它可能包含 `(`、`.` 等正则字符）；`Matcher.quoteReplacement` 让 `new_string` 里的 `$`、`\` 按字面替换。替换全部时用 `String.replace`，它本来就是按字面处理的。

#### `GlobTool`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/filesystem/GlobTool.java
package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

/** 按 glob 模式查找文件，返回相对路径。 */
final class GlobTool implements Tool {

    private static final int MAX_RESULTS = 50;

    @Override
    public String name() {
        return "fs_glob";
    }

    @Override
    public String description() {
        return "按 glob 模式查找文件，例如 **/*.java、docs/*.md。返回相对路径，最多 50 条。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "pattern":{"type":"string","description":"glob 模式，例如 **/*.java"},
              "path":{"type":"string","description":"从哪个目录开始查找，默认工作区根目录"}},
             "required":["pattern"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Path base = WorkspacePaths.resolve(context.workspace(), arguments.optionalString("path").orElse("."));
        if (!Files.isDirectory(base)) {
            return ToolResult.error("目录不存在：" + arguments.optionalString("path").orElse("."));
        }
        PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + arguments.string("pattern"));
        List<String> found = new ArrayList<>();
        Files.walkFileTree(base, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                context.cancel().throwIfCancelled();
                return !dir.equals(base) && WorkspacePaths.SKIPPED_DIRECTORIES.contains(dir.getFileName().toString())
                    ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                Path relative = base.relativize(file);
                if (matcher.matches(relative) || matcher.matches(file.getFileName())) {
                    found.add(WorkspacePaths.display(context.workspace(), file));
                }
                return found.size() > MAX_RESULTS ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        if (found.isEmpty()) {
            return ToolResult.ok("没有匹配的文件");
        }
        String listing = String.join("\n", found.subList(0, Math.min(MAX_RESULTS, found.size())));
        return ToolResult.ok(found.size() > MAX_RESULTS ? listing + "\n…（超过 " + MAX_RESULTS + " 条，请缩小范围）" : listing);
    }
}
```

`FileSystems.getDefault().getPathMatcher("glob:" + pattern)` 是 JDK 自带的 glob 匹配。`Files.walkFileTree` 遍历目录树，`preVisitDirectory` 返回 `SKIP_SUBTREE` 跳过噪音目录，结果够数时返回 `TERMINATE` 提前结束。

注意 Java 的 glob 语义：`**/*.txt` 要求路径里至少有一个目录分隔符，所以**不匹配工作区根目录下的文件**。想同时找根目录的文件，要用 `*.txt` 再搜一次，或者用 `{*.txt,**/*.txt}`。这是一个容易踩的坑，可以考虑在工具说明里提示模型。

#### `GrepTool`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/filesystem/GrepTool.java
package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 用正则搜索文件内容，返回 {@code 文件:行号: 内容}。跳过大文件和二进制文件。 */
final class GrepTool implements Tool {

    private static final int MAX_RESULTS = 30;
    private static final long MAX_FILE_BYTES = 1_000_000;

    @Override
    public String name() {
        return "fs_grep";
    }

    @Override
    public String description() {
        return "用正则表达式搜索文件内容，返回 文件:行号: 内容，最多 30 条。可以用 glob 只搜某类文件。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "pattern":{"type":"string","description":"正则表达式"},
              "glob":{"type":"string","description":"只搜索文件名匹配的文件，例如 *.java"},
              "path":{"type":"string","description":"从哪个目录开始搜索，默认工作区根目录"}},
             "required":["pattern"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws IOException {
        Pattern pattern;
        try {
            pattern = Pattern.compile(arguments.string("pattern"));
        } catch (PatternSyntaxException e) {
            return ToolResult.error("正则表达式不合法：" + e.getDescription());
        }
        Path base = WorkspacePaths.resolve(context.workspace(), arguments.optionalString("path").orElse("."));
        PathMatcher filter = arguments.optionalString("glob")
            .map(g -> FileSystems.getDefault().getPathMatcher("glob:" + g)).orElse(null);
        List<String> hits = new ArrayList<>();
        Files.walkFileTree(base, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                context.cancel().throwIfCancelled();
                return !dir.equals(base) && WorkspacePaths.SKIPPED_DIRECTORIES.contains(dir.getFileName().toString())
                    ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.size() > MAX_FILE_BYTES || (filter != null && !filter.matches(file.getFileName()))) {
                    return FileVisitResult.CONTINUE;
                }
                search(file, pattern, context, hits);
                return hits.size() >= MAX_RESULTS ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
        return ToolResult.ok(hits.isEmpty() ? "没有匹配的内容" : String.join("\n", hits));
    }

    private static void search(Path file, Pattern pattern, ToolContext context, List<String> hits) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (MalformedInputException e) {
            return;
        } catch (IOException e) {
            return;
        }
        String name = WorkspacePaths.display(context.workspace(), file);
        for (int i = 0; i < lines.size() && hits.size() < MAX_RESULTS; i++) {
            if (pattern.matcher(lines.get(i)).find()) {
                String line = lines.get(i).strip();
                hits.add(name + ":" + (i + 1) + ": " + (line.length() > 200 ? line.substring(0, 200) + "…" : line));
            }
        }
    }
}
```

- 超过 1MB 的文件跳过：大概率是日志或二进制文件。
- 读取失败（二进制文件不是合法的 UTF-8）时跳过这个文件，不让整个搜索失败。
- 正则写错时返回错误结果，提示模型修改。

#### `FilesystemPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/filesystem/FilesystemPlugin.java
package com.pubbge.liharness.plugins.filesystem;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记读、写、改、按名查找、按内容搜索五个文件工具。所有路径都限制在工作区内。 */
public final class FilesystemPlugin implements Plugin {

    @Override
    public String id() {
        return "filesystem";
    }

    @Override
    public String description() {
        return "读写和搜索工作区里的文件";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new ReadFileTool());
        context.register(ExtensionPoints.TOOL, new WriteFileTool());
        context.register(ExtensionPoints.TOOL, new EditFileTool());
        context.register(ExtensionPoints.TOOL, new GlobTool());
        context.register(ExtensionPoints.TOOL, new GrepTool());
    }
}
```

一个插件注册五个工具：它们是同一类能力，用户要么全开，要么全关。

### 3. `web` 插件

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/web/WebFetchTool.java
package com.pubbge.liharness.plugins.web;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Pattern;

/** 抓取网页并提取正文：去掉脚本、样式和标签，合并空白。 */
final class WebFetchTool implements Tool {

    private static final int MAX_CHARS = 8000;
    private static final Pattern INVISIBLE = Pattern.compile("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>|<!--.*?-->");
    private static final Pattern BLOCK = Pattern.compile("(?i)<(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");

    private final HttpClient http;

    WebFetchTool(HttpClient http) {
        this.http = http;
    }

    @Override
    public String name() {
        return "web_fetch";
    }

    @Override
    public String description() {
        return "抓取网页并提取正文文本，用于阅读文档、查资料。最多返回 8000 个字符。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"url":{"type":"string","description":"完整的 http 或 https 地址"}},"required":["url"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception {
        URI uri = URI.create(arguments.string("url").strip());
        if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
            return ToolResult.error("只支持 http 和 https 地址");
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(20))
            .header("User-Agent", "LiHarness/0.1")
            .GET()
            .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) {
            return ToolResult.error("请求失败：HTTP " + response.statusCode());
        }
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        String text = contentType.contains("html") ? extractText(response.body()) : response.body().strip();
        return ToolResult.ok(text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) + "\n…（已截断）" : text);
    }

    static String extractText(String html) {
        String text = INVISIBLE.matcher(html).replaceAll(" ");
        text = BLOCK.matcher(text).replaceAll("\n");
        text = TAG.matcher(text).replaceAll(" ");
        text = text.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&amp;", "&");
        return text.lines().map(l -> l.replaceAll("\\s+", " ").strip()).filter(l -> !l.isEmpty())
            .reduce((a, b) -> a + "\n" + b).orElse("");
    }
}
```

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/web/WebPlugin.java
package com.pubbge.liharness.plugins.web;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.net.http.HttpClient;
import java.time.Duration;

/** 登记 web_fetch 工具。 */
public final class WebPlugin implements Plugin {

    @Override
    public String id() {
        return "web";
    }

    @Override
    public String description() {
        return "抓取网页正文";
    }

    @Override
    public void apply(PluginContext context) {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
        context.register(ExtensionPoints.TOOL, new WebFetchTool(http));
    }
}
```

`HttpClient` 配置了 `followRedirects(NORMAL)`：跟随重定向，但不会从 https 降级到 http。

### 4. `BuiltinPlugins`

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
@@ -3,11 +3,13 @@
 import com.pubbge.liharness.kernel.Plugin;
 import com.pubbge.liharness.plugins.agentloop.AgentLoopPlugin;
 import com.pubbge.liharness.plugins.calculator.CalculatorPlugin;
+import com.pubbge.liharness.plugins.filesystem.FilesystemPlugin;
 import com.pubbge.liharness.plugins.jsonlstore.JsonlStorePlugin;
 import com.pubbge.liharness.plugins.mock.MockPlugin;
 import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
 import com.pubbge.liharness.plugins.time.TimePlugin;
 import com.pubbge.liharness.plugins.weather.WeatherPlugin;
+import com.pubbge.liharness.plugins.web.WebPlugin;
 import java.util.List;
 
 /** 随应用发布的插件。顺序只决定安装顺序，启动顺序由 {@link Plugin#requires()} 决定。 */
@@ -24,6 +26,8 @@
             new TimePlugin(),
             new CalculatorPlugin(),
             new WeatherPlugin(),
+            new FilesystemPlugin(),
+            new WebPlugin(),
             new AgentLoopPlugin());
     }
 }
```

## 前端改动

无。

## 验证

建一个测试用的工作区：

```bash
mkdir -p /tmp/ws/docs && cd /tmp/ws
printf 'hello\nworld\n' > notes.txt
echo '# 标题' > docs/readme.md
ln -s /etc outside-link
```

用这个工作区启动后端：

```bash
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev --liharness.workspace=/tmp/ws
```

切换到真实模型，依次问：

| 输入 | 预期 |
|---|---|
| 工作区里有哪些 markdown 文件？ | 调用 `fs_glob` |
| 读一下 notes.txt | 调用 `fs_read`，带行号 |
| 把 notes.txt 里的 world 改成 there | 调用 `fs_edit`，然后可能再 `fs_read` 确认 |
| 哪个文件里有"标题"两个字？ | 调用 `fs_grep` |
| 读一下 /etc/hosts | 工具报错：不在工作区内 |
| 读一下 outside-link/hosts | 同样被拒绝：符号链接指向工作区外 |
| 帮我看看 https://example.com 上写了什么 | 调用 `web_fetch` |

桌面应用启动的后端，工作区是用户主目录。

## 常见问题

**`fs_glob` 用 `**/*.md` 找不到根目录下的文件。** 见上面关于 glob 语义的说明。

**macOS 上 `/tmp` 下的工作区报"不在工作区内"。** `/tmp` 是 `/private/tmp` 的符号链接。检查 `WorkspacePaths.resolve` 是否对工作区本身也取了真实路径。

## 思考题

`web_fetch` 可以访问任何 http 地址，包括 `http://127.0.0.1:端口`、`http://192.168.1.1` 这样的本机和局域网地址。如果网页内容诱导模型去访问你路由器的管理页面呢？这叫 **SSRF**（服务端请求伪造）。可以怎么限制？（提示：解析域名得到 IP，拒绝回环、私有网段和链路本地地址；注意重定向之后也要检查。）

## 小结

Agent 现在能读写文件、搜索代码、抓取网页，而且所有文件操作都被限制在工作区里。工具的输出都有上限，错误信息能指导模型的下一步。

但能力越大，风险越大：现在 Agent 可以随意修改工作区里的任何文件。下一章还要给它执行命令的能力，必须先建立护栏。→ [第 11 章](11-guardrails.md)：护栏与人工审批。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[09 会话持久化：JSONL 文件](09-jsonl-store.md) · 下一章：[11 护栏与人工审批](11-guardrails.md)
<!-- nav:end -->
