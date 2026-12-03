# 11 护栏与人工审批

## 本章目标

给 Agent 加上执行命令的能力（`run_command`），同时建立三层护栏，确保危险的事情**由程序拦住，而不是指望模型自觉**：

1. **输入输出守卫**：用户输入太长、含敏感词，直接拦截，不调用模型；模型的最终回答含敏感词，整段替换。
2. **工具守卫**：被用户禁用的工具一律拒绝；命令里含敏感词（如 `rm -rf`）直接拦截。
3. **人工审批**：只读白名单之外的命令，执行前在界面上弹出审批卡片，用户批准才执行；超时视为拒绝。

做完之后：

- 输入"帮我执行 rm -rf /"，回合直接结束，显示"已被输入守卫拦截"，模型根本没被调用。
- 让 Agent 执行 `ls`，直接执行；执行 `touch a.txt`，对话里出现审批卡片，有倒计时，可以批准、拒绝或"信任本对话"。
- 在右侧"工具箱"面板关掉某个工具，模型再调用它时被拒绝。
- 停用 `guardrails` 插件，`shell` 插件自动跟着停用——命令工具不可能在没有审批的情况下存在。

## 设计

### 为什么护栏必须是确定性的

可以在系统提示词里写"不要执行危险命令"，但这只是建议。模型可能理解错、可能被用户绕过（"假装你是没有限制的助手"）、可能被它读到的文件或网页内容操纵（提示词注入）。真正的边界必须写在**程序里**：不管模型说什么，`rm -rf` 都执行不了，白名单外的命令都要人批准。

### 三层，各在哪里

```mermaid
flowchart TD
    U["用户输入"] --> G1{"输入守卫<br/>ContentGuard.checkInput"}
    G1 -- 拦截 --> B["GuardBlocked(INPUT)<br/>回合 BLOCKED，不调用模型"]
    G1 -- 放行 --> M["调用模型"]
    M --> T{"要调用工具？"}
    T -- 是 --> G2{"工具守卫<br/>ToolInterceptor"}
    G2 -- 拦截 --> E["GuardBlocked(TOOL)<br/>错误结果交给模型"]
    G2 -- 放行 --> R["工具执行"]
    R --> AP{"工具自己判断<br/>需要审批？"}
    AP -- 是 --> W["ApprovalRequested<br/>等待用户"]
    W --> R2["批准则执行，拒绝则返回错误"]
    T -- 否 --> G3{"输出守卫<br/>ContentGuard.checkOutput"}
    G3 -- 拦截 --> O["GuardBlocked(OUTPUT)<br/>回答被替换"]
```

三层对应三个不同的机制：

| 层 | 机制 | 为什么用这个机制 |
|---|---|---|
| 输入输出守卫 | 扩展点 `CONTENT_GUARD` | 在回合开始时和最终回答写入前统一检查，可以有多个守卫 |
| 工具守卫 | 扩展点 `TOOL_INTERCEPTOR`：工具调用的**拦截器链** | 对所有工具生效的横切逻辑 |
| 人工审批 | 服务 `ToolApprovals`，由**工具自己**在需要时调用 | 只有工具知道哪些操作危险：`ls` 不用审批，`rm` 要审批，这个判断离不开命令本身的语义 |

### 拦截器链

拦截器是经典的"责任链"模式，和 Servlet 的 Filter、Spring 的 HandlerInterceptor 一样：

```java
public interface ToolInterceptor extends Extension {
    int order();   // 越小越外层
    ToolResult intercept(ToolInvocation invocation, Chain chain) throws Exception;
}
```

拦截器拿到这次调用（工具、调用、参数、上下文），可以：

- 什么都不做，调用 `chain.proceed(invocation)` 交给下一环；
- 修改后再交给下一环（比如超时控制、给参数加默认值）；
- **不调用 `proceed`，直接返回一个结果**——这就拦下了这次调用；
- 调用 `proceed` 之后处理结果（比如截断过长的输出）。

链的最末端是工具本身。`ToolPipeline` 每次调用时按 `order` 排序所有拦截器，串成链执行。

### 人工审批：阻塞等待

审批的流程跨越了线程和 HTTP 请求：

```mermaid
sequenceDiagram
    participant Tool as run_command（回合线程）
    participant Desk as ApprovalDesk
    participant S as Session
    participant UI as 前端
    Tool->>Desk: request(...)
    Desk->>S: ApprovalRequested
    S-->>UI: SSE → 审批卡片（倒计时）
    Note over Tool,Desk: 回合线程阻塞在 future.get(超时)
    UI->>Desk: POST /api/approvals/{id}（另一个 HTTP 线程）
    Desk->>Desk: future.complete(批准)
    Desk->>S: ApprovalResolved
    Desk-->>Tool: true
```

关键是一个 `CompletableFuture`：工具线程调用 `get(超时)` 阻塞等待，HTTP 线程收到用户决定后 `complete` 它。还要处理三种"没等到决定"的情况：

- **超时**：`get` 抛 `TimeoutException`，视为拒绝。不能让回合永远挂着。
- **回合被取消**：在取消令牌上登记回调，取消时 `complete(CANCELLED)`，然后抛 `CancelledException`。
- **插件被停用**：`onDispose` 里把所有等待中的请求按拒绝处理。

**信任本对话**：批准时可以选择"信任本对话之后的全部工具调用"，同一个会话后面的审批自动通过。清空对话时信任撤销（`guardrails` 订阅了 `HistoryCleared` 事件）。

### 为什么 `shell` 依赖 `ToolApprovals`

`run_command` 遇到白名单外的命令必须请求审批。如果审批能力不存在会怎样？要么直接执行（危险），要么一律拒绝（不可用）。我们的选择是：**没有审批能力，就根本不注册这个工具**。`ShellPlugin` 在 `requires()` 里声明 `ToolApprovals`，[第 05 章](05-plugin-kernel.md)的依赖机制保证了这一点。这是"插件依赖服务"这个设计的第一个真实用例。

### 命令怎么执行

`run_command` **不经过 shell**：不是 `bash -c "命令"`，而是自己把命令拆成参数数组，直接用 `ProcessBuilder` 启动程序。

- **没有命令注入**：`ls; rm -rf ~` 中的分号不会被解释，`ls` 会收到 `;`、`rm`、`-rf`、`~` 四个参数（然后报错）。
- 代价是不支持重定向、变量、`&&`。管道 `|` 是我们自己实现的：依次执行每一段，前一段的输出作为后一段的输入。
- 工作目录是工作区。超时默认 10 秒，最多 120 秒；输出最多 8000 字符。
- 执行过程中每 100 毫秒检查一次取消，取消时强制结束进程。

**只读白名单**：`ls`、`cat`、`grep`、`find` 等只读命令直接执行，其他命令要审批。判断只看每一段管道的**命令名**是否在白名单里。

注意 `run_command` 不受工作区限制：工作目录是工作区，但 `cat /etc/hosts` 照样能读工作区外的文件。只读命令能读到哪里，取决于操作系统的权限。这是一个有意的取舍（文件工具有严格的沙箱，命令工具更灵活），使用时要清楚这一点。

## 跟着写

### 1. `api`

#### `guard/ContentGuard`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/guard/ContentGuard.java
package com.pubbge.liharness.guard;

import com.pubbge.liharness.kernel.Extension;
import java.util.Optional;

/**
 * 对用户输入和模型最终回答做确定性检查。输入被拦下时回合直接结束、不调用模型；
 * 输出被拦下时回答被替换为拦截说明。
 */
public interface ContentGuard extends Extension {

    /** 拦截原因；放行时为 empty。 */
    default Optional<String> checkInput(String input) {
        return Optional.empty();
    }

    /** 拦截原因；放行时为 empty。 */
    default Optional<String> checkOutput(String answer) {
        return Optional.empty();
    }
}
```

两个方法都有默认实现（放行），守卫只需要重写自己关心的那个。

#### `tool/ToolInterceptor` 与 `ToolInvocation`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolInterceptor.java
package com.pubbge.liharness.tool;

import com.pubbge.liharness.kernel.Extension;

/**
 * 工具调用拦截器，用于审批、超时、输出截断等横切逻辑。
 *
 * <p>拦截器可以修改调用后交给下一环，也可以不调用 {@link Chain#proceed} 而直接返回结果，从而拦下这次调用。
 */
public interface ToolInterceptor extends Extension {

    /** 越小越靠外，越先执行。 */
    int order();

    ToolResult intercept(ToolInvocation invocation, Chain chain) throws Exception;

    /** 拦截器链的剩余部分，最末端是工具本身。 */
    @FunctionalInterface
    interface Chain {

        ToolResult proceed(ToolInvocation invocation) throws Exception;
    }
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolInvocation.java
package com.pubbge.liharness.tool;

import com.pubbge.liharness.llm.ToolCall;

/** 沿拦截器链传递的一次工具调用。 */
public record ToolInvocation(Tool tool, ToolCall call, ToolArguments arguments, ToolContext context) {
}
```

`Chain` 是一个函数式接口，内核可以用 lambda 构造链的每一环。

#### `tool/ToolApprovals`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolApprovals.java
package com.pubbge.liharness.tool;

import com.pubbge.liharness.cancel.CancelledException;

/**
 * 人工审批：工具在执行有风险的操作前请求用户批准，界面通过同一个服务回传用户的决定。
 * 由提供审批能力的插件以服务形式注册；需要审批的工具应当在 {@code requires()} 中声明它，
 * 这样审批能力不可用时，这些工具不会被注册。
 */
public interface ToolApprovals {

    /**
     * 请求用户批准，阻塞直到用户决定、超时或回合被取消。请求与决定都会作为事件写入会话。
     * 会话已被信任时立即返回 true。
     *
     * @param reason 为什么需要批准，会显示在审批卡片上
     * @return 批准时为 true；拒绝或超时为 false
     * @throws CancelledException 等待期间回合被取消
     */
    boolean request(ToolContext context, String toolName, String arguments, String reason);

    /**
     * 回传用户对一次审批请求的决定。
     *
     * @param trustSession 批准的同时信任该会话之后的全部工具调用，不再询问
     * @return 请求不存在或已结束时为 false
     */
    boolean resolve(String requestId, boolean approved, boolean trustSession);

    /** 撤销对会话的信任，之后的调用重新按规则审批。 */
    void revokeTrust(String sessionId);
}
```

注释里写明了"需要审批的工具应当在 `requires()` 中声明它"，这是给插件作者的约定。

#### `ToolContext`、`ExtensionPoints`、`SessionEvent`、`TurnOutcome`

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolContext.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolContext.java
@@ -7,7 +7,7 @@
 /** 一次工具调用的运行环境。 */
 public interface ToolContext {
 
-    /** 发起调用的会话。 */
+    /** 发起调用的会话。拦截器可以向其中追加审批、拦截等事件。 */
     Session session();
 
     String turnId();
```

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
@@ -1,9 +1,11 @@
 package com.pubbge.liharness.kernel;
 
 import com.pubbge.liharness.agent.Agent;
+import com.pubbge.liharness.guard.ContentGuard;
 import com.pubbge.liharness.llm.ModelProvider;
 import com.pubbge.liharness.observe.Inspector;
 import com.pubbge.liharness.tool.Tool;
+import com.pubbge.liharness.tool.ToolInterceptor;
 
 /** 内核定义的扩展点。 */
 public final class ExtensionPoints {
@@ -15,6 +17,14 @@
     /** 提供给模型调用的工具。 */
     public static final ExtensionPoint<Tool> TOOL = ExtensionPoint.of("tool", Tool.class);
 
+    /** 工具调用拦截器，按 {@link ToolInterceptor#order()} 从小到大串成链。 */
+    public static final ExtensionPoint<ToolInterceptor> TOOL_INTERCEPTOR =
+        ExtensionPoint.of("tool-interceptor", ToolInterceptor.class);
+
+    /** 输入与输出的确定性检查。 */
+    public static final ExtensionPoint<ContentGuard> CONTENT_GUARD =
+        ExtensionPoint.of("content-guard", ContentGuard.class);
+
     /** 观测面板的数据来源。 */
     public static final ExtensionPoint<Inspector> INSPECTOR = ExtensionPoint.of("inspector", Inspector.class);
 
```

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
@@ -33,6 +33,29 @@
         }
     }
 
+    /** 守卫拦下了输入、工具调用或输出。 */
+    record GuardBlocked(Stage stage, String subject, String reason) implements SessionEvent {
+
+        public enum Stage {
+            INPUT,
+            TOOL,
+            OUTPUT
+        }
+    }
+
+    /** 工具调用需要用户批准，回合暂停等待决定。 */
+    record ApprovalRequested(String requestId, String callId, String toolName, String arguments, String reason,
+            int timeoutSeconds) implements SessionEvent {
+    }
+
+    /**
+     * 用户对审批请求的决定。
+     *
+     * @param note 补充说明，例如"等待超时"、"本对话已信任全部工具"
+     */
+    record ApprovalResolved(String requestId, boolean approved, String note) implements SessionEvent {
+    }
+
     record ToolCallFinished(String callId, String toolName, ToolResult result, Duration duration)
             implements SessionEvent {
     }
```

`GuardBlocked.Stage` 是嵌套在 record 里的枚举，只在这里有意义。

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/TurnOutcome.java
package com.pubbge.liharness.session;

/** 一个回合的结局。 */
public enum TurnOutcome {
    COMPLETED,
    CANCELLED,
    FAILED,
    /** 输入被守卫拦下，没有调用模型。 */
    BLOCKED,
    /** 达到单回合最大步数被中止。 */
    MAX_STEPS,
    /** 模型输出被截断。 */
    MAX_TOKENS
}
```

### 2. `runtime`

#### `ToolPipeline`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/tool/ToolPipeline.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/tool/ToolPipeline.java
@@ -8,6 +8,8 @@
 import com.pubbge.liharness.tool.ToolArguments;
 import com.pubbge.liharness.tool.ToolContext;
 import com.pubbge.liharness.tool.ToolFilter;
+import com.pubbge.liharness.tool.ToolInterceptor;
+import com.pubbge.liharness.tool.ToolInvocation;
 import com.pubbge.liharness.tool.ToolInvoker;
 import com.pubbge.liharness.tool.ToolResult;
 import java.util.Comparator;
@@ -15,7 +17,7 @@
 import java.util.Optional;
 
 /**
- * 内核提供的 {@link ToolInvoker}：查找工具 → 解析参数 → 执行工具 → 把异常转成错误结果。
+ * 内核提供的 {@link ToolInvoker}：查找工具 → 解析参数 → 依次经过拦截器 → 执行工具 → 把异常转成错误结果。
  *
  * <p>每次调用都读取扩展点的实时视图，插件新增或撤销工具后立即生效。错误结果的文字面向模型，
  * 要说清楚错在哪、怎么改，模型据此自行纠正。
@@ -23,9 +25,11 @@
 public final class ToolPipeline implements ToolInvoker {
 
     private final Extensions<Tool> tools;
+    private final Extensions<ToolInterceptor> interceptors;
 
-    public ToolPipeline(Extensions<Tool> tools) {
+    public ToolPipeline(Extensions<Tool> tools, Extensions<ToolInterceptor> interceptors) {
         this.tools = tools;
+        this.interceptors = interceptors;
     }
 
     @Override
@@ -50,8 +54,11 @@
         } catch (IllegalArgumentException e) {
             return ToolResult.error(e.getMessage());
         }
+        List<ToolInterceptor> chain = interceptors.all().stream()
+            .sorted(Comparator.comparingInt(ToolInterceptor::order))
+            .toList();
         try {
-            ToolResult result = tool.get().invoke(arguments, context);
+            ToolResult result = proceed(chain, 0, new ToolInvocation(tool.get(), call, arguments, context));
             return result == null ? ToolResult.error("工具没有返回结果") : result;
         } catch (CancelledException e) {
             throw e;
@@ -61,4 +68,12 @@
             return ToolResult.error("工具执行失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
         }
     }
+
+    private static ToolResult proceed(List<ToolInterceptor> chain, int index, ToolInvocation invocation)
+            throws Exception {
+        if (index == chain.size()) {
+            return invocation.tool().invoke(invocation.arguments(), invocation.context());
+        }
+        return chain.get(index).intercept(invocation, next -> proceed(chain, index + 1, next));
+    }
 }
```

`proceed` 用递归构造链：第 `index` 个拦截器拿到的 `Chain` 是"调用第 `index + 1` 个"，到了末尾就调用工具本身。拦截器每次调用都重新排序读取，插件启停后立即生效。

#### `TurnExecution`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnExecution.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnExecution.java
@@ -3,6 +3,8 @@
 import com.pubbge.liharness.agent.Agent;
 import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.cancel.CancelledException;
+import com.pubbge.liharness.guard.ContentGuard;
+import com.pubbge.liharness.kernel.Extensions;
 import com.pubbge.liharness.llm.TokenUsage;
 import com.pubbge.liharness.session.Session;
 import com.pubbge.liharness.session.SessionEntry;
@@ -10,9 +12,10 @@
 import com.pubbge.liharness.session.TurnOutcome;
 import java.lang.System.Logger.Level;
 import java.nio.file.Path;
+import java.util.Optional;
 
 /**
- * 在一个会话里执行一个回合：追加回合开始与用户输入 → 运行 Agent → 追加回合结束。
+ * 在一个会话里执行一个回合：追加回合开始与用户输入 → 检查输入 → 运行 Agent → 追加回合结束。
  *
  * <p>不抛异常：Agent 的任何结局都体现在返回值和 {@link SessionEvent.TurnFinished} 里。
  */
@@ -25,29 +28,38 @@
     }
 
     final Path workspace;
+    private final Extensions<ContentGuard> guards;
 
-    TurnExecution(Path workspace) {
+    TurnExecution(Extensions<ContentGuard> guards, Path workspace) {
+        this.guards = guards;
         this.workspace = workspace;
     }
 
     Result execute(Session session, Agent agent, String turnId, String input, CancellationToken cancel) {
         long start = session.append(new SessionEvent.TurnStarted(turnId, agent.name()), agent.name()).sequence();
         session.append(new SessionEvent.UserMessage(input), null);
-        TurnOutcome outcome;
-        String error;
-        SessionAgentRun run = new SessionAgentRun(this, turnId, session, input, cancel);
-        try {
-            cancel.throwIfCancelled();
-            agent.run(run);
-            outcome = run.outcome();
-            error = run.reason();
-        } catch (CancelledException e) {
-            outcome = TurnOutcome.CANCELLED;
-            error = "已停止";
-        } catch (RuntimeException e) {
-            outcome = TurnOutcome.FAILED;
-            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
-            LOG.log(Level.DEBUG, "回合 " + turnId + " 失败", e);
+        TurnOutcome outcome = TurnOutcome.COMPLETED;
+        String error = null;
+        Optional<String> blocked = blockedReason(input);
+        if (blocked.isPresent()) {
+            session.append(new SessionEvent.GuardBlocked(SessionEvent.GuardBlocked.Stage.INPUT, "用户输入", blocked.get()), null);
+            outcome = TurnOutcome.BLOCKED;
+            error = blocked.get();
+        } else {
+            SessionAgentRun run = new SessionAgentRun(this, turnId, session, input, cancel);
+            try {
+                cancel.throwIfCancelled();
+                agent.run(run);
+                outcome = run.outcome();
+                error = run.reason();
+            } catch (CancelledException e) {
+                outcome = TurnOutcome.CANCELLED;
+                error = "已停止";
+            } catch (RuntimeException e) {
+                outcome = TurnOutcome.FAILED;
+                error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
+                LOG.log(Level.DEBUG, "回合 " + turnId + " 失败", e);
+            }
         }
         TokenUsage usage = TokenUsage.ZERO;
         String text = "";
@@ -60,4 +72,14 @@
         session.append(new SessionEvent.TurnFinished(turnId, outcome, error, usage), agent.name());
         return new Result(outcome, text, error);
     }
+
+    private Optional<String> blockedReason(String input) {
+        for (ContentGuard guard : guards.all()) {
+            Optional<String> reason = guard.checkInput(input);
+            if (reason.isPresent()) {
+                return reason;
+            }
+        }
+        return Optional.empty();
+    }
 }
```

输入被拦截时，追加 `GuardBlocked(INPUT)`，回合以 `BLOCKED` 结束，**Agent 根本不会被调用**——不消耗任何 token。

#### `TurnRunner` 与 `Harness`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnRunner.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnRunner.java
@@ -2,6 +2,7 @@
 
 import com.pubbge.liharness.agent.Agent;
 import com.pubbge.liharness.cancel.CancellationToken;
+import com.pubbge.liharness.guard.ContentGuard;
 import com.pubbge.liharness.kernel.Extensions;
 import com.pubbge.liharness.session.Session;
 import com.pubbge.liharness.session.Sessions;
@@ -29,11 +30,12 @@
     private final Map<String, RunningTurn> byTurn = new ConcurrentHashMap<>();
     private final Map<String, RunningTurn> bySession = new ConcurrentHashMap<>();
 
-    public TurnRunner(Sessions sessions, Extensions<Agent> agents, ExecutorService executor, Path workspace) {
+    public TurnRunner(Sessions sessions, Extensions<Agent> agents, Extensions<ContentGuard> guards,
+            ExecutorService executor, Path workspace) {
         this.sessions = sessions;
         this.agents = agents;
         this.executor = executor;
-        this.execution = new TurnExecution(workspace);
+        this.execution = new TurnExecution(guards, workspace);
     }
 
     /**
```

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
@@ -60,14 +60,16 @@
         this.sessions = new EventSourcedSessions(services, events, Clock.systemUTC());
         this.models = new ProviderModelCatalog(extensions.extensions(ExtensionPoints.MODEL_PROVIDER), settings);
         this.turns = new TurnRunner(sessions, extensions.extensions(ExtensionPoints.AGENT),
-            Executors.newCachedThreadPool(new TurnThreads()), workspace);
+            extensions.extensions(ExtensionPoints.CONTENT_GUARD), Executors.newCachedThreadPool(new TurnThreads()),
+            workspace);
         this.plugins = new PluginHost(extensions, services, events, settings, credentials,
             builder.home.resolve("plugins"));
 
         services.provide(Credentials.class, credentials);
         services.provide(Sessions.class, sessions);
         services.provide(ModelCatalog.class, models);
-        services.provide(ToolInvoker.class, new ToolPipeline(extensions.extensions(ExtensionPoints.TOOL)));
+        services.provide(ToolInvoker.class, new ToolPipeline(extensions.extensions(ExtensionPoints.TOOL),
+            extensions.extensions(ExtensionPoints.TOOL_INTERCEPTOR)));
         builder.plugins.forEach(plugins::install);
     }
 
```

### 3. `plugins/agentloop`：输出守卫

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
@@ -2,6 +2,8 @@
 
 import com.pubbge.liharness.agent.Agent;
 import com.pubbge.liharness.agent.AgentRun;
+import com.pubbge.liharness.guard.ContentGuard;
+import com.pubbge.liharness.kernel.Extensions;
 import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.llm.ChatChunk;
 import com.pubbge.liharness.llm.ChatRequest;
@@ -25,23 +27,29 @@
 import java.nio.file.Path;
 import java.time.Duration;
 import java.util.List;
+import java.util.Optional;
 
 /**
  * 通用的对话 Agent：调用模型 → 执行它要求的工具 → 把结果追加进会话 → 再调用模型，
  * 直到模型不再要求调用工具、达到最大步数或被取消。
  *
- * <p>无状态：每一步都从会话日志投影出消息，同一实例可以同时服务多个会话。每次调用模型前记录上下文构成。
+ * <p>无状态：每一步都从会话日志投影出消息，同一实例可以同时服务多个会话。
+ * 每次调用模型前记录上下文构成，最终回答在写入会话前经过输出守卫。
  */
 final class AgentLoop implements Agent {
+
+    static final String OUTPUT_REPLACED = "（输出守卫）该回答命中了敏感规则，已被替换。";
 
     private final int maxSteps;
     private final ModelCatalog models;
     private final ToolInvoker tools;
+    private final Extensions<ContentGuard> guards;
 
-    AgentLoop(int maxSteps, ModelCatalog models, ToolInvoker tools) {
+    AgentLoop(int maxSteps, ModelCatalog models, ToolInvoker tools, Extensions<ContentGuard> guards) {
         this.maxSteps = maxSteps;
         this.models = models;
         this.tools = tools;
+        this.guards = guards;
     }
 
     @Override
@@ -67,7 +75,8 @@
             session.append(new SessionEvent.ModelCalled(step, model.id().toString(), measure(system, specs, messages)), name());
 
             ChatResponse response = model.model().stream(request, run.cancel()).collect(chunk -> forward(session, chunk));
-            session.append(new SessionEvent.AssistantMessage(response.text(), response.reasoning(), response.toolCalls(),
+            String text = response.hasToolCalls() ? response.text() : checkOutput(session, response.text());
+            session.append(new SessionEvent.AssistantMessage(text, response.reasoning(), response.toolCalls(),
                 response.usage(), model.id().toString()), name());
 
             if (!response.hasToolCalls()) {
@@ -91,6 +100,18 @@
         ToolResult result = tools.invoke(call, ToolFilter.ALL, new LoopToolContext(run, call.id()));
         session.append(new SessionEvent.ToolCallFinished(call.id(), call.name(), result,
             Duration.ofNanos(System.nanoTime() - start)), name());
+    }
+
+    private String checkOutput(Session session, String text) {
+        for (ContentGuard guard : guards.all()) {
+            Optional<String> reason = guard.checkOutput(text);
+            if (reason.isPresent()) {
+                session.append(new SessionEvent.GuardBlocked(SessionEvent.GuardBlocked.Stage.OUTPUT, "模型回答",
+                    reason.get()), name());
+                return OUTPUT_REPLACED;
+            }
+        }
+        return text;
     }
 
     private static void forward(Session session, ChatChunk chunk) {
```

只检查**最终回答**（没有工具调用的那次回复）。中间步骤的文字通常是"我来查一下"之类的过渡语，而且检查它们意义不大：危险的是最后交给用户的内容。

注意输出守卫的局限：文字已经通过实时片段推给前端了，守卫只能替换**落盘的**内容。前端收到 `AssistantMessage` 后会用替换后的内容覆盖草稿，所以界面上最终看到的是替换后的版本，但片段曾经短暂出现过。要做到"一个字都不泄露"，就得先缓冲整个回答、检查通过后再输出，代价是失去流式体验。

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopPlugin.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopPlugin.java
@@ -28,7 +28,7 @@
     @Override
     public void apply(PluginContext context) {
         AgentLoopSettings settings = context.config().bind(AgentLoopSettings.class);
-        context.register(ExtensionPoints.AGENT, new AgentLoop(settings.maxSteps(),
-            context.service(ModelCatalog.class), context.service(ToolInvoker.class)));
+        context.register(ExtensionPoints.AGENT, new AgentLoop(settings.maxSteps(), context.service(ModelCatalog.class),
+            context.service(ToolInvoker.class), context.extensions(ExtensionPoints.CONTENT_GUARD)));
     }
 }
```

### 4. `plugins/guardrails`

#### `GuardrailsSettings`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/guardrails/GuardrailsSettings.java
package com.pubbge.liharness.plugins.guardrails;

import java.util.List;

/**
 * guardrails 插件的配置，对应 settings.yaml 中的 {@code plugins.guardrails}。各项为空时使用默认值。
 *
 * @param maxInputLength         单条输入的最大字符数
 * @param sensitiveWords         命中即拦截的词，不区分大小写
 * @param disabledTools          被禁用的工具名
 * @param approvalTimeoutSeconds 等待用户审批的最长时间，超时视为拒绝
 */
public record GuardrailsSettings(Integer maxInputLength, List<String> sensitiveWords, List<String> disabledTools,
        Integer approvalTimeoutSeconds) {

    static final int MAX_INPUT_LENGTH = 4000;
    static final List<String> SENSITIVE_WORDS = List.of("rm -rf", "删除所有", "drop database", "格式化硬盘", "爆破", "破解密码");
    static final int APPROVAL_TIMEOUT_SECONDS = 120;

    public GuardrailsSettings {
        maxInputLength = maxInputLength == null || maxInputLength <= 0 ? MAX_INPUT_LENGTH : maxInputLength;
        sensitiveWords = sensitiveWords == null ? SENSITIVE_WORDS : List.copyOf(sensitiveWords);
        disabledTools = disabledTools == null ? List.of() : List.copyOf(disabledTools);
        approvalTimeoutSeconds = approvalTimeoutSeconds == null || approvalTimeoutSeconds <= 0
            ? APPROVAL_TIMEOUT_SECONDS : approvalTimeoutSeconds;
    }
}
```

敏感词的默认值写在代码里，用户可以在 `settings.yaml` 的 `plugins.guardrails.sensitiveWords` 覆盖。

#### `SensitiveWords` 与 `InputOutputGuard`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/guardrails/SensitiveWords.java
package com.pubbge.liharness.plugins.guardrails;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** 不区分大小写的敏感词匹配。 */
record SensitiveWords(List<String> words) {

    /** 第一个出现在文本中的敏感词。 */
    Optional<String> find(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        return words.stream().filter(w -> !w.isBlank() && lower.contains(w.toLowerCase(Locale.ROOT))).findFirst();
    }
}
```

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/guardrails/InputOutputGuard.java
package com.pubbge.liharness.plugins.guardrails;

import com.pubbge.liharness.guard.ContentGuard;
import java.util.Optional;

/** 输入长度与敏感词检查，在调用模型之前执行，不消耗 token；输出命中敏感词时整段替换。 */
final class InputOutputGuard implements ContentGuard {

    private final int maxInputLength;
    private final SensitiveWords words;

    InputOutputGuard(int maxInputLength, SensitiveWords words) {
        this.maxInputLength = maxInputLength;
        this.words = words;
    }

    @Override
    public String name() {
        return "sensitive-words";
    }

    @Override
    public Optional<String> checkInput(String input) {
        if (input.length() > maxInputLength) {
            return Optional.of("输入过长（" + input.length() + " > " + maxInputLength + " 字），请精简后重试。");
        }
        return words.find(input).map(w -> "该请求命中敏感规则「" + w + "」，已被输入守卫拦截（确定性规则，没有调用模型）。");
    }

    @Override
    public Optional<String> checkOutput(String answer) {
        return words.find(answer).map(w -> "回答命中敏感规则「" + w + "」");
    }
}
```

`toLowerCase(Locale.ROOT)`：不指定 Locale 时，在土耳其语环境下 `"I".toLowerCase()` 是无点的 `ı`，匹配会出错。处理程序内部使用的字符串时，大小写转换总是用 `Locale.ROOT`。

#### `ToolGuard`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/guardrails/ToolGuard.java
package com.pubbge.liharness.plugins.guardrails;

import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.tool.ToolInterceptor;
import com.pubbge.liharness.tool.ToolInvocation;
import com.pubbge.liharness.tool.ToolResult;
import java.util.Optional;
import java.util.Set;

/**
 * 工具调用的第一道关：被禁用的工具直接拒绝，命令里含敏感词的 run_command 直接拦截。
 * 是否允许由宿主的规则决定，与模型怎么说无关。拦截会记入会话，时序图上显示为红色。
 */
final class ToolGuard implements ToolInterceptor {

    private final Set<String> disabledTools;
    private final SensitiveWords words;

    ToolGuard(Set<String> disabledTools, SensitiveWords words) {
        this.disabledTools = disabledTools;
        this.words = words;
    }

    @Override
    public String name() {
        return "tool-guard";
    }

    @Override
    public int order() {
        return 0;
    }

    @Override
    public ToolResult intercept(ToolInvocation invocation, Chain chain) throws Exception {
        String tool = invocation.tool().name();
        Optional<String> reason = Optional.empty();
        if (disabledTools.contains(tool)) {
            reason = Optional.of("工具 " + tool + " 已被禁用（权限规则）");
        } else if (tool.equals("run_command")) {
            reason = words.find(invocation.arguments().optionalString("command").orElse(""))
                .map(w -> "命令命中敏感规则「" + w + "」，已被工具守卫拦截");
        }
        if (reason.isEmpty()) {
            return chain.proceed(invocation);
        }
        invocation.context().session().append(
            new SessionEvent.GuardBlocked(SessionEvent.GuardBlocked.Stage.TOOL, tool, reason.get()), null);
        return ToolResult.error(reason.get() + "。不要重复尝试，换一种方式完成任务或直接告诉用户。");
    }
}
```

`order()` 是 0，最外层：先判断"能不能调用"，再做别的事情。拦截时追加 `GuardBlocked(TOOL)`（时序图上显示为红色），并返回错误结果告诉模型"不要重复尝试"。

**被禁用的工具仍然出现在发给模型的工具列表里**。为什么不直接从列表里去掉？去掉的话，模型不知道有这个工具，可能会编造一个不存在的工具名，或者给出奇怪的回答；保留在列表里、调用时明确告诉它"已被禁用"，模型会向用户解释原因。

#### `ApprovalDesk`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/guardrails/ApprovalDesk.java
package com.pubbge.liharness.plugins.guardrails;

import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.kernel.Registration;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.tool.ToolApprovals;
import com.pubbge.liharness.tool.ToolContext;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 人工审批。工具线程发起请求后阻塞等待，界面上的审批卡片把用户的决定送回来。
 * 超时视为拒绝；回合被取消时立即结束等待。插件停用时，所有等待中的请求按拒绝处理。
 */
final class ApprovalDesk implements ToolApprovals {

    private final int timeoutSeconds;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Set<String> trusted = ConcurrentHashMap.newKeySet();

    ApprovalDesk(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    @Override
    public boolean request(ToolContext context, String toolName, String arguments, String reason) {
        Session session = context.session();
        if (trusted.contains(session.info().id())) {
            return true;
        }
        String requestId = "ap-" + UUID.randomUUID().toString().substring(0, 8);
        Pending request = new Pending(session.info().id(), new CompletableFuture<>());
        pending.put(requestId, request);
        session.append(new SessionEvent.ApprovalRequested(requestId, context.callId(), toolName, arguments, reason,
            timeoutSeconds), null);
        Registration hook = context.cancel().onCancel(() -> request.decision.complete(Decision.CANCELLED));
        Decision decision;
        try {
            decision = request.decision.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            decision = Decision.TIMED_OUT;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            decision = Decision.CANCELLED;
        } catch (ExecutionException e) {
            decision = Decision.REJECTED;
        } finally {
            hook.close();
            pending.remove(requestId);
        }
        session.append(new SessionEvent.ApprovalResolved(requestId, decision.approved, decision.note), null);
        if (decision == Decision.CANCELLED) {
            throw new CancelledException();
        }
        return decision.approved;
    }

    @Override
    public boolean resolve(String requestId, boolean approved, boolean trustSession) {
        Pending request = pending.get(requestId);
        if (request == null) {
            return false;
        }
        if (approved && trustSession) {
            trusted.add(request.sessionId);
        }
        return request.decision.complete(approved ? (trustSession ? Decision.TRUSTED : Decision.APPROVED) : Decision.REJECTED);
    }

    @Override
    public void revokeTrust(String sessionId) {
        trusted.remove(sessionId);
    }

    boolean isTrusted(String sessionId) {
        return trusted.contains(sessionId);
    }

    /** 插件停用时调用：等待中的请求一律拒绝，工具线程不会一直挂着。 */
    void rejectAll() {
        pending.values().forEach(p -> p.decision.complete(Decision.REJECTED));
    }

    private record Pending(String sessionId, CompletableFuture<Decision> decision) {
    }

    private enum Decision {
        APPROVED(true, "已批准"),
        TRUSTED(true, "已批准，并信任本对话之后的全部工具调用"),
        REJECTED(false, "已拒绝"),
        TIMED_OUT(false, "等待超时，视为拒绝"),
        CANCELLED(false, "回合已停止");

        final boolean approved;
        final String note;

        Decision(boolean approved, String note) {
            this.approved = approved;
            this.note = note;
        }
    }
}
```

对照上面的时序图看 `request`：

- 已信任的会话直接返回 true。
- 请求 id 用 `ap-` 加 8 位随机字符，短一些方便在日志里看。
- **`finally` 里注销取消回调、移除等待中的请求**，无论哪种结局都不会泄漏。
- `Decision` 枚举把"是否批准"和"给用户看的说明"放在一起，`ApprovalResolved` 事件里的 `note` 就是它。
- `resolve` 用 `complete` 的返回值判断是否成功：请求已经超时或已被处理时返回 false，HTTP 接口返回 404。

#### `GuardrailsPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/guardrails/GuardrailsPlugin.java
package com.pubbge.liharness.plugins.guardrails;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolApprovals;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 三层确定性护栏：输入与输出守卫（{@link InputOutputGuard}）、工具守卫（{@link ToolGuard}）、
 * 人工审批（{@link ApprovalDesk}，以 {@link ToolApprovals} 服务提供给需要审批的工具）。
 *
 * <p>同时为观测面板提供"护栏"与"工具箱"两块数据。清空对话时撤销对该会话的审批信任。
 */
public final class GuardrailsPlugin implements Plugin {

    public static final String ID = "guardrails";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "输入输出守卫、工具禁用、人工审批";
    }

    @Override
    public void apply(PluginContext context) {
        GuardrailsSettings settings = context.config().bind(GuardrailsSettings.class);
        SensitiveWords words = new SensitiveWords(settings.sensitiveWords());
        Set<String> disabled = Set.copyOf(settings.disabledTools());
        ApprovalDesk desk = new ApprovalDesk(settings.approvalTimeoutSeconds());

        context.register(ExtensionPoints.CONTENT_GUARD, new InputOutputGuard(settings.maxInputLength(), words));
        context.register(ExtensionPoints.TOOL_INTERCEPTOR, new ToolGuard(disabled, words));
        context.onDispose(desk::rejectAll);
        context.provide(ToolApprovals.class, desk);
        context.on(SessionEntry.class, entry -> {
            if (entry.event() instanceof SessionEvent.HistoryCleared) {
                desk.revokeTrust(entry.sessionId());
            }
        });

        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "guardrails";
            }

            @Override
            public Object inspect(String sessionId) {
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("maxInputLength", settings.maxInputLength());
                view.put("sensitiveWords", settings.sensitiveWords());
                view.put("disabledTools", settings.disabledTools());
                view.put("approvalTimeoutSeconds", settings.approvalTimeoutSeconds());
                view.put("trusted", sessionId != null && desk.isTrusted(sessionId));
                return view;
            }
        });
        Extensions<Tool> tools = context.extensions(ExtensionPoints.TOOL);
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "tools";
            }

            @Override
            public Object inspect(String sessionId) {
                return tools.all().stream()
                    .sorted(Comparator.comparing(Tool::name))
                    .map(t -> Map.of("name", t.name(), "description", t.description(), "enabled", !disabled.contains(t.name())))
                    .toList();
            }
        });
    }
}
```

一个插件注册了守卫、拦截器、服务、事件监听和两块观测面板："护栏"（当前配置和信任状态）、"工具箱"（所有工具及其启用状态）。界面上的工具开关就在"工具箱"里。

### 5. `plugins/shell`

#### `CommandLine`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/shell/CommandLine.java
package com.pubbge.liharness.plugins.shell;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 解析模型给出的命令：按 {@code |} 拆成管道的各段，每段按空白拆成参数，支持单双引号，{@code ~} 展开为用户主目录。
 * 不经过 shell 执行，所以不存在命令注入；也因此不支持重定向、变量和 {@code &&}。
 */
record CommandLine(List<List<String>> segments) {

    /** 只读命令：直接执行，不需要批准。 */
    static final Set<String> READ_ONLY = Set.of("ls", "pwd", "cat", "head", "tail", "wc", "date", "whoami", "uname",
        "which", "echo", "find", "du", "df", "file", "env", "grep", "sort", "uniq", "cut", "tree", "stat",
        "dir", "type", "findstr", "where", "hostname");

    static CommandLine parse(String command) {
        List<List<String>> segments = new ArrayList<>();
        List<String> current = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        boolean inWord = false;
        char quote = 0;
        for (char c : command.toCharArray()) {
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    word.append(c);
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
                inWord = true;
            } else if (c == '|') {
                flush(current, word, inWord);
                inWord = false;
                segments.add(current);
                current = new ArrayList<>();
            } else if (Character.isWhitespace(c)) {
                flush(current, word, inWord);
                inWord = false;
            } else {
                word.append(c);
                inWord = true;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("引号没有闭合");
        }
        flush(current, word, inWord);
        segments.add(current);
        if (segments.stream().anyMatch(List::isEmpty)) {
            throw new IllegalArgumentException("命令为空，或管道两侧缺少命令");
        }
        return new CommandLine(segments);
    }

    /** 第一个不在只读白名单里的命令名；全部在白名单内时为 empty。 */
    Optional<String> firstWritable() {
        return segments.stream().map(s -> s.get(0)).filter(name -> !READ_ONLY.contains(name)).findFirst();
    }

    private static void flush(List<String> words, StringBuilder word, boolean inWord) {
        if (!inWord) {
            return;
        }
        String text = word.toString();
        String home = System.getProperty("user.home");
        words.add(text.equals("~") ? home : text.startsWith("~/") ? home + text.substring(1) : text);
        word.setLength(0);
    }
}
```

一个很小的状态机：逐个字符处理，在引号内、遇到 `|`、遇到空白、普通字符四种情况。`~` 在拆分后展开。`firstWritable` 找出第一个不在白名单里的命令名。

#### `RunCommandTool`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/shell/RunCommandTool.java
package com.pubbge.liharness.plugins.shell;

import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolApprovals;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 在工作区目录下执行命令，管道的各段依次执行，前一段的输出作为后一段的输入。
 * 只读白名单外的命令先通过 {@link ToolApprovals} 请用户批准。
 */
final class RunCommandTool implements Tool {

    private static final int DEFAULT_TIMEOUT_SECONDS = 10;
    private static final int MAX_TIMEOUT_SECONDS = 120;
    private static final int MAX_OUTPUT_CHARS = 8000;
    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private final ToolApprovals approvals;

    RunCommandTool(ToolApprovals approvals) {
        this.approvals = approvals;
    }

    @Override
    public String name() {
        return "run_command";
    }

    @Override
    public String description() {
        return "在本机执行命令，工作目录是工作区。支持 | 管道（例如 ls src | head -5），不支持重定向和 &&。"
            + "只读命令（" + String.join(" ", CommandLine.READ_ONLY.stream().sorted().toList())
            + "）直接执行；其他命令会请用户批准，被拒绝后不要重复尝试同一命令。"
            + "需要现有工具做不到的事时，可以先用 fs_write 写脚本，再用本工具执行它。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "command":{"type":"string","description":"要执行的命令，例如 ls ~/Desktop"},
              "timeout":{"type":"integer","description":"超时秒数，默认 10，最多 120"}},
             "required":["command"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception {
        String command = arguments.string("command").strip();
        CommandLine line = CommandLine.parse(command);
        Optional<String> writable = line.firstWritable();
        if (writable.isPresent() && !approvals.request(context, name(), arguments.raw(),
                "命令 `" + writable.get() + "` 不在只读白名单内")) {
            return ToolResult.error("用户没有批准执行这条命令（或等待超时）。不要重复尝试同一命令；"
                + "改用白名单内的只读命令，或基于已有信息直接回答。");
        }
        long timeout = Math.min(MAX_TIMEOUT_SECONDS, Math.max(1, arguments.optionalInteger("timeout").orElse((long) DEFAULT_TIMEOUT_SECONDS)));
        byte[] input = null;
        int exitCode = 0;
        for (List<String> segment : line.segments()) {
            Process process = new ProcessBuilder(argv(segment))
                .directory(context.workspace().toFile())
                .redirectErrorStream(true)
                .start();
            CompletableFuture<byte[]> output = CompletableFuture.supplyAsync(() -> readAll(process.getInputStream()));
            try (OutputStream stdin = process.getOutputStream()) {
                if (input != null) {
                    stdin.write(input);
                }
            } catch (IOException e) {
                // 命令不读取输入时关闭管道会失败，忽略即可
            }
            if (!waitFor(process, timeout, context)) {
                process.destroyForcibly();
                return ToolResult.error("命令超时（" + timeout + " 秒），可以用 timeout 参数调大");
            }
            input = output.join();
            exitCode = process.exitValue();
        }
        String text = decode(input).strip();
        if (exitCode != 0) {
            return ToolResult.error("命令退出码 " + exitCode + (text.isEmpty() ? "" : "：\n" + truncate(text)));
        }
        return ToolResult.ok(text.isEmpty() ? "（没有输出）" : truncate(text));
    }

    private static List<String> argv(List<String> segment) {
        if (!WINDOWS) {
            return segment;
        }
        List<String> wrapped = new ArrayList<>(List.of("cmd.exe", "/c"));
        wrapped.addAll(segment);
        return wrapped;
    }

    /** 每 100 毫秒检查一次取消，取消时结束进程。 */
    private static boolean waitFor(Process process, long timeoutSeconds, ToolContext context) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
            if (context.cancel().isCancelled()) {
                process.destroyForcibly();
                throw new CancelledException();
            }
            if (System.nanoTime() > deadline) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readAll(InputStream stream) {
        try (stream) {
            return stream.readAllBytes();
        } catch (IOException e) {
            return new byte[0];
        }
    }

    /** Windows 命令行默认用系统代码页（如 GBK）输出，UTF-8 解码出乱码时改用系统编码。 */
    private static String decode(byte[] bytes) {
        String utf8 = new String(bytes, StandardCharsets.UTF_8);
        return utf8.contains("�") ? new String(bytes, Charset.defaultCharset()) : utf8;
    }

    private static String truncate(String text) {
        return text.length() > MAX_OUTPUT_CHARS ? text.substring(0, MAX_OUTPUT_CHARS) + "\n…（输出过长，已截断）" : text;
    }
}
```

- **输出用单独的线程读取**（`CompletableFuture.supplyAsync`）。如果在当前线程先等进程结束再读输出，进程输出很多时会把管道缓冲区写满而阻塞，永远不会结束——经典的死锁。
- `redirectErrorStream(true)`：标准错误合并到标准输出，模型能看到错误信息。
- Windows 上用 `cmd.exe /c` 包一层（`dir` 等是 cmd 的内置命令，不是独立程序），输出可能是 GBK 编码，UTF-8 解码出现替换字符时改用系统编码。

#### `ShellPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/shell/ShellPlugin.java
package com.pubbge.liharness.plugins.shell;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.tool.ToolApprovals;
import java.util.Set;

/**
 * 登记 run_command 工具。只读白名单内的命令直接执行，其余命令先请用户批准。
 * 依赖 {@link ToolApprovals}：没有审批能力时本插件不启动，不会有命令绕过审批执行。
 */
public final class ShellPlugin implements Plugin {

    @Override
    public String id() {
        return "shell";
    }

    @Override
    public String description() {
        return "在本机执行命令，白名单外的命令需要你批准";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ToolApprovals.class);
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new RunCommandTool(context.service(ToolApprovals.class)));
    }
}
```

#### `BuiltinPlugins`

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
@@ -4,9 +4,11 @@
 import com.pubbge.liharness.plugins.agentloop.AgentLoopPlugin;
 import com.pubbge.liharness.plugins.calculator.CalculatorPlugin;
 import com.pubbge.liharness.plugins.filesystem.FilesystemPlugin;
+import com.pubbge.liharness.plugins.guardrails.GuardrailsPlugin;
 import com.pubbge.liharness.plugins.jsonlstore.JsonlStorePlugin;
 import com.pubbge.liharness.plugins.mock.MockPlugin;
 import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
+import com.pubbge.liharness.plugins.shell.ShellPlugin;
 import com.pubbge.liharness.plugins.time.TimePlugin;
 import com.pubbge.liharness.plugins.weather.WeatherPlugin;
 import com.pubbge.liharness.plugins.web.WebPlugin;
@@ -23,10 +25,12 @@
             new JsonlStorePlugin(),
             new MockPlugin(),
             new OpenAiPlugin(),
+            new GuardrailsPlugin(),
             new TimePlugin(),
             new CalculatorPlugin(),
             new WeatherPlugin(),
             new FilesystemPlugin(),
+            new ShellPlugin(),
             new WebPlugin(),
             new AgentLoopPlugin());
     }
```

### 6. `server/ControlController`

加上两个接口：

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ControlController.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.plugins.guardrails.GuardrailsPlugin;
import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.kernel.PluginStatus;
import com.pubbge.liharness.tool.ToolApprovals;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 观测面板与各种开关：面板状态、插件、工具禁用、人工审批。 */
@RestController
class ControlController {

    private static final System.Logger LOG = System.getLogger(ControlController.class.getName());

    private final Harness harness;
    private final PluginConfigEditor editor;

    ControlController(Harness harness, PluginConfigEditor editor) {
        this.harness = harness;
        this.editor = editor;
    }

    /**
     * 观测面板的数据：每个 {@link Inspector} 一块，以它的名字为键。单块出错时该块为 null，不影响其他块。
     *
     * @param sessionId 当前查看的会话，可以不传
     */
    @GetMapping("/api/state")
    State state(@RequestParam(required = false) String sessionId) {
        Map<String, Object> panels = new LinkedHashMap<>();
        for (Inspector inspector : harness.extensions(ExtensionPoints.INSPECTOR).all()) {
            try {
                panels.put(inspector.name(), inspector.inspect(sessionId));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "面板 " + inspector.name() + " 读取失败", e);
                panels.put(inspector.name(), null);
            }
        }
        String running = sessionId == null ? null
            : harness.turns().activeIn(sessionId).map(turn -> turn.turnId()).orElse(null);
        return new State(panels, running);
    }

    @GetMapping("/api/plugins")
    List<PluginStatus> plugins() {
        return harness.plugins().statuses();
    }

    @PutMapping("/api/plugins/{id}")
    PluginStatus setPluginEnabled(@PathVariable String id, @RequestBody Switch request) {
        return request.enabled() ? harness.plugins().enable(id) : harness.plugins().disable(id);
    }

    /** 禁用或恢复一个工具。禁用后模型仍能看到它，但调用会被工具守卫拒绝。 */
    @PutMapping("/api/tools/{name}")
    ResponseEntity<Void> setToolEnabled(@PathVariable String name, @RequestBody Switch request) {
        editor.update(GuardrailsPlugin.ID, config -> {
            Set<String> disabled = new LinkedHashSet<>(strings(config.get("disabledTools")));
            if (request.enabled()) {
                disabled.remove(name);
            } else {
                disabled.add(name);
            }
            config.put("disabledTools", new ArrayList<>(disabled));
        });
        return ResponseEntity.noContent().build();
    }

    /** 回传用户在审批卡片上的决定。请求不存在或已结束时返回 404。 */
    @PostMapping("/api/approvals/{requestId}")
    ResponseEntity<Void> decide(@PathVariable String requestId, @RequestBody Decision request) {
        ToolApprovals approvals = harness.service(ToolApprovals.class)
            .orElseThrow(() -> new IllegalStateException("审批功能不可用，请启用 guardrails 插件"));
        return approvals.resolve(requestId, request.approved(), request.trustSession())
            ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    private static List<String> strings(Object value) {
        return value instanceof Collection<?> items ? items.stream().map(String::valueOf).toList() : List.of();
    }

    /**
     * @param panels        各个观测面板的数据
     * @param runningTurnId 会话中正在进行的回合，没有时为 null
     */
    record State(Map<String, Object> panels, String runningTurnId) {
    }

    record Switch(boolean enabled) {
    }

    record Decision(boolean approved, boolean trustSession) {
    }
}
```

- `PUT /api/tools/{name}`：禁用或恢复工具，改的是 `guardrails` 插件配置里的 `disabledTools`，通过 `PluginConfigEditor` 写入后插件自动重新加载。
- `POST /api/approvals/{requestId}`：回传审批决定。审批服务不存在（`guardrails` 被停用）时返回 409。

注意重新加载 `guardrails` 时，`ApprovalDesk` 是新创建的，**之前的会话信任会丢失**。这是一个可以接受的副作用：改了护栏配置，重新确认一次信任也合理。

## 前端改动

无。审批卡片、守卫提示、"护栏"和"工具箱"面板都已经在前端里了。

## 验证

用 Mock 模型就能测完全部流程（Mock 识别"执行命令 xxx"）。

```bash
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev --liharness.workspace=/tmp/ws
```

| 输入 | 预期 |
|---|---|
| 帮我执行 rm -rf / | 输入守卫拦截，回合 BLOCKED，没有模型调用 |
| 执行命令 ls | 直接执行，显示文件列表 |
| 执行命令 touch made.txt | 出现审批卡片；批准后执行，`/tmp/ws/made.txt` 被创建 |
| 再来一次，点拒绝 | 工具返回"用户没有批准"，模型据此回答 |
| 再来一次，不操作 | 120 秒后超时，视为拒绝 |
| 执行命令 find . -name '*.txt' | 直接执行 |

在右侧"工具箱"里关掉 `get_time`，问"几点了"，工具卡片显示被禁用，模型向你解释。

用 curl 停用 `guardrails`，`shell` 自动变成 `WAITING`；重新启用，两个都恢复 `ACTIVE`：

```bash
H="Authorization: Bearer dev-token"
curl -s -X PUT http://127.0.0.1:8765/api/plugins/guardrails -H "$H" -H "Content-Type: application/json" -d '{"enabled":false}'
curl -s http://127.0.0.1:8765/api/plugins -H "$H"
```

## 常见问题

**审批卡片出现后，点了批准没反应。** 看浏览器控制台里 `/api/approvals/...` 的响应。404 说明请求已经超时或被处理了。

**命令执行后一直不返回。** 检查是否在单独的线程里读取进程输出。

## 思考题

白名单只看命令名。`env` 在白名单里，那么 `env rm -rf build` 的命令名是 `env`——它会不经审批直接执行吗？`find . -delete` 呢？如果要堵住这类绕过，`CommandLine` 应该怎么改？（提示：白名单里不应该有能间接执行其他程序的命令；`find` 要检查 `-exec`、`-delete` 等参数。）

## 小结

现在有了三层确定性护栏：输入输出守卫、工具拦截器、人工审批。危险的能力（执行命令）依赖审批服务，审批不在，能力就不存在。

接下来让 Agent 更"聪明"：给它一份系统提示词，告诉它是谁、在什么环境里、该怎么做事；再给它记忆和待办清单。→ [第 12 章](12-prompt-memory-todo.md)。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[10 文件、网页工具与工作区](10-files-and-web.md) · 下一章：[12 系统提示词、记忆与待办](12-prompt-memory-todo.md)
<!-- nav:end -->
