# 15 多 Agent：角色文件、委派与组合

## 本章目标

到目前为止只有一个 Agent `default`。这一章让 Agent 变成可以**配置**、可以**互相调用**、可以**组合**的东西：

1. **角色文件**：一个 md 文件定义一个 Agent——名字、说明、用哪个模型、能用哪些工具、最多几步，正文是角色说明。不写代码就能新增一个"只读的代码评审员"。
2. **委派**：一个 Agent 可以把任务交给另一个 Agent，在独立的**子会话**里完成，只拿回结论。
3. **子代理工具** `subagent`：让模型自己决定什么时候把一个子任务派出去，主对话的上下文里只留结论，不被大量中间过程挤满。
4. **组合**：用 `Agents.sequence / parallel / loop` 把已有的 Agent 组合成新的 Agent，比如"规划 → 执行 → 评审"。

做完之后：

- 说"帮我调研一下北京天气适不适合办运动会"，Mock 模型调用 `subagent` 工具，工具卡片显示"子代理执行中…"，时序图里出现委派；主对话里只有子代理的结论。
- 在角色目录放一个 `reviewer.md`，`GET /api/agents` 就多了一个 `reviewer`；用它发起的回合只能看到你允许的三个工具。

## 设计

### 角色 vs 驱动

"Agent"其实混合了两件事：

- **角色**：它是谁、能用什么——名字、说明、模型、工具、步数上限、角色提示词。这是**数据**。
- **驱动**：它怎么运行——"调模型 → 执行工具"的循环？先规划再执行？三个 Agent 并行投票？这是**代码**。

绝大多数 Agent 的驱动方式都一样（[第 08 章](08-tools.md)的 Agent Loop），区别只在角色。所以：

- 角色用 `AgentProfile` 表示，通常来自一个 md 文件；
- `agent-loop` 插件读取所有角色文件，为每一个创建一个由 `AgentLoop` 驱动的 Agent；
- 需要不同驱动方式时，写 Java 代码实现 `Agent` 接口（或者用 `Agents` 组合）。

```mermaid
flowchart LR
    subgraph 数据
        P1["default（内置）"]
        P2["subagent（内置）"]
        P3["reviewer.md"]
    end
    subgraph agent-loop 插件
        L["AgentLoop × 3"]
    end
    subgraph Java 插件
        C["Agents.sequence(...)<br/>自定义 Agent"]
    end
    P1 & P2 & P3 --> L --> EP["扩展点 AGENT"]
    C --> EP
```

### 委派：每次都是一个子会话

`AgentRun.delegate(agent, input)`：

1. 创建一个**子会话**（`parentId` 是当前会话）；
2. 在父会话里追加 `DelegationStarted(childSessionId, agent, input)`；
3. 在子会话里执行一个完整的回合（同样有 `TurnStarted`、`UserMessage`、……、`TurnFinished`）；
4. 在父会话里追加 `DelegationFinished(childSessionId, outcome)`；
5. 返回 `AgentResult(sessionId, outcome, text, error)`。

为什么要一个独立的子会话？

- **上下文隔离**：子 Agent 的几十步中间过程（搜索、读文件、试错）留在子会话里，父会话只拿到结论。这是委派最大的价值：父 Agent 的上下文保持干净。
- **复用全部机制**：子回合就是一个普通的回合，投影、守卫、工具、事件、持久化全部照常工作，不需要为子 Agent 写任何特殊代码。
- **可追溯**：结果里带着子会话 id，可以打开它看完整过程。

一些细节：

- 子回合在**当前线程**里同步执行（父 Agent 本来就在等它）。
- 子回合用父令牌的**子令牌**：父回合被取消，子回合跟着取消（[第 04 章](04-cancel-and-errors.md)的 `child()` 在这里用上了）。
- 子回合**不检查输入**：输入来自模型，不是用户。
- 会话列表只显示顶层会话；删除父会话时一起删除子会话；子会话不做压缩。
- `parallel(delegations)`：把多个委派放到回合线程池里并发执行，全部结束后按顺序返回。
- `delegate(agent, input, Class<T>)`：要求对方只输出 JSON，解析成指定的类型（通常是一个 record）。解析失败时把错误告诉对方，让它重试一次。这是让 Agent 之间传递**结构化数据**的简单办法。

### Agent 之间的依赖是"软"的

一个组合 Agent（比如 `team = planner → coder → reviewer`）依赖其他 Agent 存在。这个依赖要不要像插件的服务依赖那样，影响插件的启停？

不要。Agent 可能来自 md 文件、来自不同的插件，用户随时会增删角色文件；如果因为缺一个 `reviewer.md` 就让整个插件停用，太脆弱了。所以：

- Agent 通过 `dependsOn()` **声明**它会委派哪些 Agent；
- **回合开始前**检查：缺少依赖时直接报错（"team 无法运行：缺少 reviewer"），不会跑到一半才失败；
- `GET /api/agents` 列出每个 Agent 缺少的依赖，界面可以据此提示；
- 不影响任何插件的生命周期。

### 子代理工具

`subagent` 是一个普通的工具，它在 `invoke` 里调用 `context.delegate("subagent", task)`。内置的 `subagent` 角色有专门的说明（"在独立的上下文里完成子任务，只输出精炼的结论"），并且**不能再使用 `subagent` 工具**（`ToolFilter.except(Set.of("subagent"))`），避免无限递归。

工具和 Agent 通过 `ToolContext.delegate` 打通：工具不需要知道 `AgentRun`，`AgentLoop` 在 `LoopToolContext` 里把委派转给本次运行。

### 组合

`Agents` 提供三种最常见的组合方式，组合结果本身也是一个 Agent：

```java
Agents.sequence("team", "规划、执行、评审", "planner", "coder", "reviewer");  // 前一个的输出是后一个的输入
Agents.parallel("panel", "三个视角", "optimist", "pessimist", "realist");     // 同一输入并行，结果拼接
Agents.loop("polish", "反复润色", "editor", 3, r -> r.text().contains("LGTM")); // 反复执行直到满足条件
```

更复杂的编排（根据规划结果决定派给谁、并行执行多个子任务……）就直接实现 `Agent` 接口，用 `run.delegate(...)`、`run.parallel(...)` 写普通的 Java 代码。将来接入外部的编排框架（如 Google ADK），也是写一个这样的 Agent 做适配。

## 跟着写

### 1. `api/agent`

#### `AgentProfile`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/agent/AgentProfile.java
package com.pubbge.liharness.agent;

import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.tool.ToolFilter;
import java.util.Objects;

/**
 * 一个角色的定义，通常来自一份 md 文件。它只描述"是谁、能用什么"，怎么运行由驱动它的 {@link Agent} 实现决定。
 *
 * @param model        为 null 时使用全局默认模型
 * @param instructions 角色说明，会成为系统提示词的一部分
 * @param maxSteps     单回合最多调用模型的次数
 */
public record AgentProfile(
        String name, String description, ModelId model, ToolFilter tools, String instructions, int maxSteps) {

    public AgentProfile {
        Objects.requireNonNull(name, "name");
        description = description == null ? "" : description;
        tools = tools == null ? ToolFilter.ALL : tools;
        instructions = instructions == null ? "" : instructions;
        if (maxSteps <= 0) {
            throw new IllegalArgumentException("maxSteps 必须为正数");
        }
    }
}
```

#### `Agent`

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/agent/Agent.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/agent/Agent.java
@@ -1,16 +1,25 @@
 package com.pubbge.liharness.agent;
 
 import com.pubbge.liharness.kernel.Extension;
+import java.util.Set;
 
 /**
- * 可以在会话中选用的 Agent。名字全局唯一。
+ * 可以在会话中选用、也可以被其他 Agent 委派的 Agent。名字全局唯一。
  *
  * <p>实现必须线程安全：同一实例会同时服务多个会话。每次运行的状态都应放在 {@link #run} 的局部变量里。
  */
 public interface Agent extends Extension {
 
-    /** 给界面看的一句话说明。 */
+    /** 给界面和委派方看的一句话说明。 */
     String description();
+
+    /**
+     * 运行时会委派的其他 Agent。只用于运行前检查和界面提示：缺少任何一个时，回合不会开始。
+     * 它不影响插件的启停，Agent 之间不形成生命周期上的依赖。
+     */
+    default Set<String> dependsOn() {
+        return Set.of();
+    }
 
     /**
      * 在 {@link AgentRun#session()} 中跑一个回合，过程以事件形式追加到会话日志。
```

#### `AgentRun`、`AgentResult`、`AgentException`、`Delegation`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/agent/AgentRun.java
package com.pubbge.liharness.agent;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.TurnOutcome;
import java.nio.file.Path;
import java.util.List;

/**
 * 一次 Agent 运行的上下文，由内核创建。编排型 Agent 通过它调用其他 Agent，每次调用都在独立的子会话中进行。
 */
public interface AgentRun {

    String turnId();

    /** 本次运行所在的会话。用户输入已经作为第一条事件追加进去。 */
    Session session();

    String input();

    Path workspace();

    CancellationToken cancel();

    /**
     * 调用另一个 Agent 并等待它结束。它的中间过程留在子会话里，这里只拿到结果。
     * 子 Agent 失败时不抛异常，结果的 {@link AgentResult#outcome()} 说明原因。
     *
     * @throws IllegalArgumentException 没有这个 Agent
     * @throws com.pubbge.liharness.cancel.CancelledException 本次运行被取消
     */
    AgentResult delegate(String agent, String input);

    /**
     * 同 {@link #delegate(String, String)}，并要求对方按 outputType 的结构返回 JSON，解析成对象。
     * 解析失败时会让对方重试一次。
     *
     * @throws AgentException 子 Agent 没有成功结束，或重试后仍无法解析
     */
    <T> T delegate(String agent, String input, Class<T> outputType);

    /** 并行执行多个委派，全部结束后按传入顺序返回结果。 */
    List<AgentResult> parallel(List<Delegation> delegations);

    /** 以本 Agent 的名义写出最终回答，追加为一条助手消息。 */
    void reply(String text);

    /**
     * 说明本次运行没有正常完成的原因，例如达到最大步数。{@link #run} 正常返回而没有调用本方法时，结局为 COMPLETED。
     *
     * @param reason 展示给用户的说明
     */
    void endWith(TurnOutcome outcome, String reason);
}
```

`delegate` 的两个版本对失败的处理不同：返回 `AgentResult` 的版本**不抛异常**，调用方看 `outcome` 自己决定；结构化的版本拿不到可用的结果时抛 `AgentException`，因为它没有办法返回一个"失败的 T"。

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/agent/AgentResult.java
package com.pubbge.liharness.agent;

import com.pubbge.liharness.session.TurnOutcome;

/**
 * 一次委派的结果。
 *
 * @param sessionId 子会话 id，可据此查看完整过程
 * @param text      子 Agent 的最终回答
 * @param error     失败原因；成功时为 null
 */
public record AgentResult(String sessionId, TurnOutcome outcome, String text, String error) {

    public boolean succeeded() {
        return outcome == TurnOutcome.COMPLETED;
    }
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/agent/AgentException.java
package com.pubbge.liharness.agent;

/** 委派没有得到可用的结果。 */
public final class AgentException extends RuntimeException {

    private final AgentResult result;

    public AgentException(String message, AgentResult result) {
        super(message);
        this.result = result;
    }

    public AgentResult result() {
        return result;
    }
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/agent/Delegation.java
package com.pubbge.liharness.agent;

import java.util.Objects;

/** 一项委派：把 input 交给名为 agent 的 Agent。 */
public record Delegation(String agent, String input) {

    public Delegation {
        Objects.requireNonNull(agent, "agent");
        Objects.requireNonNull(input, "input");
    }

    public static Delegation of(String agent, String input) {
        return new Delegation(agent, input);
    }
}
```

#### `Agents`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/agent/Agents.java
package com.pubbge.liharness.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

/**
 * 用已注册的 Agent 组合出新的 Agent。组合出的 Agent 需要再注册到 {@code ExtensionPoints.AGENT} 才能使用，
 * 它的 {@link Agent#dependsOn()} 会自动填为参与组合的 Agent。
 *
 * <pre>{@code
 * Agent team = Agents.sequence("team", "按规划、执行、评审的顺序完成任务", "planner", "coder", "reviewer");
 * context.register(ExtensionPoints.AGENT, team);
 * }</pre>
 */
public final class Agents {

    private Agents() {
    }

    /** 依次委派，前一个的回答作为后一个的输入，最后一个的回答作为本 Agent 的回答。任一步失败即终止。 */
    public static Agent sequence(String name, String description, String... steps) {
        List<String> agents = List.of(steps);
        requireNotEmpty(agents);
        return new Composite(name, description, Set.copyOf(agents), run -> {
            String input = run.input();
            for (String agent : agents) {
                AgentResult result = run.delegate(agent, input);
                if (!result.succeeded()) {
                    throw new AgentException(agent + " 没有完成：" + result.error(), result);
                }
                input = result.text();
            }
            run.reply(input);
        });
    }

    /** 把同一输入并行交给多个 Agent，回答按传入顺序以分隔线拼接。 */
    public static Agent parallel(String name, String description, String... branches) {
        List<String> agents = List.of(branches);
        requireNotEmpty(agents);
        return new Composite(name, description, Set.copyOf(agents), run -> {
            List<Delegation> delegations = new ArrayList<>(agents.size());
            agents.forEach(agent -> delegations.add(Delegation.of(agent, run.input())));
            List<String> answers = new ArrayList<>(agents.size());
            for (AgentResult result : run.parallel(delegations)) {
                answers.add(result.succeeded() ? result.text() : "（失败：" + result.error() + "）");
            }
            run.reply(String.join("\n\n---\n\n", answers));
        });
    }

    /**
     * 反复委派同一个 Agent，每轮把上一轮的回答作为输入，直到 until 满足或达到 maxRounds。
     * 最后一轮的回答作为本 Agent 的回答。
     */
    public static Agent loop(String name, String description, String agent, int maxRounds,
            Predicate<AgentResult> until) {
        Objects.requireNonNull(until, "until");
        if (maxRounds <= 0) {
            throw new IllegalArgumentException("maxRounds 必须为正数");
        }
        return new Composite(name, description, Set.of(agent), run -> {
            String input = run.input();
            for (int round = 1; round <= maxRounds; round++) {
                AgentResult result = run.delegate(agent, input);
                if (!result.succeeded()) {
                    throw new AgentException(agent + " 没有完成：" + result.error(), result);
                }
                input = result.text();
                if (until.test(result)) {
                    break;
                }
            }
            run.reply(input);
        });
    }

    private static void requireNotEmpty(List<String> agents) {
        if (agents.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个 Agent");
        }
    }

    private record Composite(String name, String description, Set<String> dependsOn, Body body) implements Agent {

        Composite {
            Objects.requireNonNull(name, "name");
            description = description == null ? "" : description;
        }

        @Override
        public void run(AgentRun run) {
            body.run(run);
        }
    }

    @FunctionalInterface
    private interface Body {

        void run(AgentRun run);
    }
}
```

- `Composite` 是一个私有的 record，实现了 `Agent`；`dependsOn` 自动填为参与组合的 Agent。
- 组合的逻辑写成 lambda（`Body`），三种组合只是三段不同的 lambda。
- 这个类在 `api` 里：插件作者直接用，不需要依赖 runtime。

#### `ToolContext`、`SessionEvent`、`ExtensionPoints`

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolContext.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolContext.java
@@ -1,5 +1,6 @@
 package com.pubbge.liharness.tool;
 
+import com.pubbge.liharness.agent.AgentResult;
 import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.session.Session;
 import java.nio.file.Path;
@@ -22,4 +23,11 @@
 
     /** 报告进度，界面上会实时显示。耗时较长的工具应当定期调用。 */
     void progress(String message);
+
+    /**
+     * 把任务委派给另一个 Agent，在子会话中执行并等待结果。
+     *
+     * @throws IllegalArgumentException 没有这个 Agent
+     */
+    AgentResult delegate(String agent, String input);
 }
```

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
@@ -64,6 +64,13 @@
             implements SessionEvent {
     }
 
+    /** 本会话把一项任务委派给另一个 Agent，过程记录在子会话中。 */
+    record DelegationStarted(String childSessionId, String agent, String input) implements SessionEvent {
+    }
+
+    record DelegationFinished(String childSessionId, TurnOutcome outcome) implements SessionEvent {
+    }
+
     /** 回合结束。每个 {@link TurnStarted} 都恰好对应一个这条事件。 */
     record TurnFinished(String turnId, TurnOutcome outcome, String error, TokenUsage usage) implements SessionEvent {
     }
```

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
@@ -33,7 +33,7 @@
     /** 观测面板的数据来源。 */
     public static final ExtensionPoint<Inspector> INSPECTOR = ExtensionPoint.of("inspector", Inspector.class);
 
-    /** 可以在会话中选用的 Agent。 */
+    /** 可以在会话中选用、也可以被其他 Agent 委派的 Agent。 */
     public static final ExtensionPoint<Agent> AGENT = ExtensionPoint.of("agent", Agent.class);
 
     private ExtensionPoints() {
```

### 2. `runtime/agent`

#### `SessionAgentRun`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/SessionAgentRun.java
package com.pubbge.liharness.runtime.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentException;
import com.pubbge.liharness.agent.AgentResult;
import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.agent.Delegation;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/** 绑定到一个会话的 {@link AgentRun}。委派时为子 Agent 创建子会话和子取消令牌，在当前线程同步执行。 */
final class SessionAgentRun implements AgentRun {

    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();

    private final TurnExecution execution;
    private final String turnId;
    private final String agent;
    private final Session session;
    private final String input;
    private final CancellationToken cancel;
    private TurnOutcome outcome = TurnOutcome.COMPLETED;
    private String reason;

    SessionAgentRun(TurnExecution execution, String turnId, String agent, Session session, String input,
            CancellationToken cancel) {
        this.execution = execution;
        this.turnId = turnId;
        this.agent = agent;
        this.session = session;
        this.input = input;
        this.cancel = cancel;
    }

    @Override
    public String turnId() {
        return turnId;
    }

    @Override
    public Session session() {
        return session;
    }

    @Override
    public String input() {
        return input;
    }

    @Override
    public Path workspace() {
        return execution.workspace;
    }

    @Override
    public CancellationToken cancel() {
        return cancel;
    }

    @Override
    public AgentResult delegate(String agentName, String task) {
        Agent target = execution.agents.find(agentName)
            .orElseThrow(() -> new IllegalArgumentException("没有名为 " + agentName + " 的 Agent"));
        cancel.throwIfCancelled();
        Session child = execution.sessions.createChild(session.info().id());
        session.append(new SessionEvent.DelegationStarted(child.info().id(), agentName, task), agent);
        TurnExecution.Result result = execution.execute(child, target, UUID.randomUUID().toString(), task,
            cancel.child(), false);
        session.append(new SessionEvent.DelegationFinished(child.info().id(), result.outcome()), agent);
        cancel.throwIfCancelled();
        return new AgentResult(child.info().id(), result.outcome(), result.text(), result.error());
    }

    @Override
    public <T> T delegate(String agentName, String task, Class<T> outputType) {
        String request = task + "\n\n只输出一个 JSON 对象，不要输出其他任何文字。字段：" + describe(outputType);
        AgentResult result = delegate(agentName, request);
        for (int attempt = 0; attempt < 2; attempt++) {
            if (!result.succeeded()) {
                throw new AgentException(agentName + " 没有完成：" + result.error(), result);
            }
            try {
                return MAPPER.readValue(stripFence(result.text()), outputType);
            } catch (JsonProcessingException e) {
                if (attempt == 1) {
                    throw new AgentException(agentName + " 的输出无法解析为 " + outputType.getSimpleName(), result);
                }
                result = delegate(agentName, request + "\n\n上一次的输出无法解析（" + e.getOriginalMessage()
                    + "），请只输出 JSON 对象。");
            }
        }
        throw new IllegalStateException("不可达");
    }

    @Override
    public List<AgentResult> parallel(List<Delegation> delegations) {
        List<CompletableFuture<AgentResult>> futures = new ArrayList<>(delegations.size());
        for (Delegation delegation : delegations) {
            futures.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return delegate(delegation.agent(), delegation.input());
                } catch (IllegalArgumentException e) {
                    return new AgentResult(null, TurnOutcome.FAILED, "", e.getMessage());
                }
            }, execution.executor));
        }
        List<AgentResult> results = futures.stream().map(CompletableFuture::join).toList();
        cancel.throwIfCancelled();
        return results;
    }

    @Override
    public void reply(String text) {
        session.append(new SessionEvent.AssistantMessage(text, "", List.of(), TokenUsage.ZERO, null), agent);
    }

    @Override
    public void endWith(TurnOutcome outcome, String reason) {
        this.outcome = outcome;
        this.reason = reason;
    }

    TurnOutcome outcome() {
        return outcome;
    }

    String reason() {
        return reason;
    }

    private static String describe(Class<?> type) {
        if (!type.isRecord()) {
            return type.getSimpleName();
        }
        return Arrays.stream(type.getRecordComponents())
            .map(c -> c.getName() + "(" + c.getType().getSimpleName() + ")")
            .collect(Collectors.joining("、"));
    }

    private static String stripFence(String text) {
        String trimmed = text.strip();
        if (trimmed.startsWith("```")) {
            int firstLine = trimmed.indexOf('\n');
            int closing = trimmed.lastIndexOf("```");
            if (firstLine > 0 && closing > firstLine) {
                return trimmed.substring(firstLine + 1, closing).strip();
            }
        }
        return trimmed;
    }
}
```

对照上面的委派流程看 `delegate`：创建子会话 → 父会话追加 `DelegationStarted` → 用 `execution.execute` 执行子回合（子令牌、不检查输入）→ 父会话追加 `DelegationFinished` → 再检查一次取消。

`delegate(…, Class<T>)`：

- 在任务后面追加要求"只输出一个 JSON 对象，字段：…"。字段说明由 `describe` 从 record 的组件自动生成（`getRecordComponents()` 是 record 专属的反射方法）。
- `stripFence` 去掉模型经常加的 ```` ```json ```` 代码块标记。
- 解析失败时带上错误原因再委派一次。

`parallel`：每个委派一个 `CompletableFuture`，跑在回合线程池上；Agent 不存在这类错误转成失败的结果，不让一个错误影响其他分支；`join` 等全部结束。

`reply`：编排型 Agent（比如 `Agents.sequence`）用它写出最终回答，追加为一条助手消息。

#### `TurnExecution`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnExecution.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnExecution.java
@@ -9,13 +9,16 @@
 import com.pubbge.liharness.session.Session;
 import com.pubbge.liharness.session.SessionEntry;
 import com.pubbge.liharness.session.SessionEvent;
+import com.pubbge.liharness.session.Sessions;
 import com.pubbge.liharness.session.TurnOutcome;
 import java.lang.System.Logger.Level;
 import java.nio.file.Path;
 import java.util.Optional;
+import java.util.concurrent.ExecutorService;
 
 /**
  * 在一个会话里执行一个回合：追加回合开始与用户输入 → 检查输入 → 运行 Agent → 追加回合结束。
+ * 顶层回合与委派出的子回合都走这里。
  *
  * <p>不抛异常：Agent 的任何结局都体现在返回值和 {@link SessionEvent.TurnFinished} 里。
  */
@@ -27,26 +30,38 @@
     record Result(TurnOutcome outcome, String text, String error) {
     }
 
+    final Sessions sessions;
+    final Extensions<Agent> agents;
+    final ExecutorService executor;
     final Path workspace;
     private final Extensions<ContentGuard> guards;
 
-    TurnExecution(Extensions<ContentGuard> guards, Path workspace) {
+    TurnExecution(Sessions sessions, Extensions<Agent> agents, Extensions<ContentGuard> guards,
+            ExecutorService executor, Path workspace) {
+        this.sessions = sessions;
+        this.agents = agents;
         this.guards = guards;
+        this.executor = executor;
         this.workspace = workspace;
     }
 
-    Result execute(Session session, Agent agent, String turnId, String input, CancellationToken cancel) {
+    /**
+     * @param checkInput 是否让 {@link ContentGuard} 检查输入。委派给子 Agent 的输入来自模型，不检查
+     */
+    Result execute(Session session, Agent agent, String turnId, String input, CancellationToken cancel,
+            boolean checkInput) {
         long start = session.append(new SessionEvent.TurnStarted(turnId, agent.name()), agent.name()).sequence();
         session.append(new SessionEvent.UserMessage(input), null);
+
         TurnOutcome outcome = TurnOutcome.COMPLETED;
         String error = null;
-        Optional<String> blocked = blockedReason(input);
+        Optional<String> blocked = checkInput ? blockedReason(input) : Optional.empty();
         if (blocked.isPresent()) {
             session.append(new SessionEvent.GuardBlocked(SessionEvent.GuardBlocked.Stage.INPUT, "用户输入", blocked.get()), null);
             outcome = TurnOutcome.BLOCKED;
             error = blocked.get();
         } else {
-            SessionAgentRun run = new SessionAgentRun(this, turnId, session, input, cancel);
+            SessionAgentRun run = new SessionAgentRun(this, turnId, agent.name(), session, input, cancel);
             try {
                 cancel.throwIfCancelled();
                 agent.run(run);
@@ -61,6 +76,7 @@
                 LOG.log(Level.DEBUG, "回合 " + turnId + " 失败", e);
             }
         }
+
         TokenUsage usage = TokenUsage.ZERO;
         String text = "";
         for (SessionEntry entry : session.entries()) {
```

持有 `sessions`、`agents`、`executor`，供 `SessionAgentRun` 委派时使用。`execute` 多了 `checkInput` 参数：顶层回合检查，子回合不检查。

#### `TurnRunner`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnRunner.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnRunner.java
@@ -3,11 +3,13 @@
 import com.pubbge.liharness.agent.Agent;
 import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.guard.ContentGuard;
+import com.pubbge.liharness.kernel.ConfigurationException;
 import com.pubbge.liharness.kernel.Extensions;
 import com.pubbge.liharness.session.Session;
 import com.pubbge.liharness.session.Sessions;
 import com.pubbge.liharness.session.TurnOutcome;
 import java.nio.file.Path;
+import java.util.List;
 import java.util.Map;
 import java.util.Optional;
 import java.util.UUID;
@@ -35,11 +37,12 @@
         this.sessions = sessions;
         this.agents = agents;
         this.executor = executor;
-        this.execution = new TurnExecution(guards, workspace);
+        this.execution = new TurnExecution(sessions, agents, guards, executor, workspace);
     }
 
     /**
      * @throws IllegalArgumentException 会话或 Agent 不存在
+     * @throws ConfigurationException   Agent 依赖的其他 Agent 不存在，消息会列出缺少的名字
      * @throws IllegalStateException    该会话已有进行中的回合
      */
     public RunningTurn start(String sessionId, String agentName, String input) {
@@ -47,6 +50,10 @@
             .orElseThrow(() -> new IllegalArgumentException("没有 id 为 " + sessionId + " 的会话"));
         Agent agent = agents.find(agentName)
             .orElseThrow(() -> new IllegalArgumentException("没有名为 " + agentName + " 的 Agent"));
+        List<String> missing = missingDependencies(agent);
+        if (!missing.isEmpty()) {
+            throw new ConfigurationException(agentName + " 无法运行：缺少 " + String.join("、", missing));
+        }
         RunningTurn turn = new RunningTurn(UUID.randomUUID().toString(), sessionId, agentName,
             new CancellationToken(), new CompletableFuture<>());
         if (bySession.putIfAbsent(sessionId, turn) != null) {
@@ -81,6 +88,11 @@
         return Optional.ofNullable(bySession.get(sessionId));
     }
 
+    /** Agent 声明依赖、但当前不存在的其他 Agent。 */
+    public List<String> missingDependencies(Agent agent) {
+        return agent.dependsOn().stream().filter(name -> agents.find(name).isEmpty()).sorted().toList();
+    }
+
     /** 取消全部进行中的回合，最多等待 5 秒让它们结束。 */
     @Override
     public void close() {
@@ -96,7 +108,7 @@
     private void run(Session session, Agent agent, RunningTurn turn, String input) {
         TurnOutcome outcome = TurnOutcome.FAILED;
         try {
-            outcome = execution.execute(session, agent, turn.turnId(), input, turn.cancel()).outcome();
+            outcome = execution.execute(session, agent, turn.turnId(), input, turn.cancel(), true).outcome();
         } finally {
             release(turn);
             turn.outcome().complete(outcome);
```

回合开始前检查 `dependsOn()`，缺少时抛 `ConfigurationException`（HTTP 422）。`missingDependencies` 是公开的，`/api/agents` 也用它。

### 3. `plugins/agentloop`

#### `AgentProfileFile`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentProfileFile.java
package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.AgentProfile;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.tool.ToolFilter;
import java.io.IOException;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * 解析角色文件：开头的 YAML front matter 给出 name、description、model、tools、disallowedTools、maxSteps，
 * 正文是角色说明。
 *
 * <pre>
 * ---
 * name: reviewer
 * description: 评审代码改动，只读不写
 * tools: [fs_read, fs_grep]
 * ---
 * 你是一名严格的代码评审者……
 * </pre>
 */
final class AgentProfileFile {

    private static final System.Logger LOG = System.getLogger(AgentProfileFile.class.getName());

    private AgentProfileFile() {
    }

    /**
     * @param fallbackName front matter 没写 name 时使用，通常是文件名
     * @throws ConfigurationException 格式错误
     */
    static AgentProfile parse(String content, String fallbackName, int defaultMaxSteps) {
        String text = content.replace("\r\n", "\n");
        Map<String, Object> meta = Map.of();
        String body = text;
        if (text.startsWith("---\n")) {
            int end = text.indexOf("\n---", 4);
            if (end < 0) {
                throw new ConfigurationException("front matter 缺少结束的 ---");
            }
            meta = frontMatter(text.substring(4, end));
            int bodyStart = text.indexOf('\n', end + 4);
            body = bodyStart < 0 ? "" : text.substring(bodyStart + 1);
        }
        String name = string(meta, "name", fallbackName);
        String model = string(meta, "model", null);
        Object steps = meta.get("maxSteps");
        try {
            return new AgentProfile(name, string(meta, "description", ""),
                model == null ? null : ModelId.parse(model),
                new ToolFilter(names(meta.get("tools")), names(meta.get("disallowedTools"))),
                body.strip(),
                steps instanceof Number n ? n.intValue() : defaultMaxSteps);
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException(e.getMessage(), e);
        }
    }

    /** 读取目录下全部 .md 文件，目录不存在时返回空列表。单个文件出错时跳过并记录日志。 */
    static List<AgentProfile> loadDirectory(Path directory, int defaultMaxSteps) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<AgentProfile> profiles = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".md")).sorted().toList()) {
                String fallback = file.getFileName().toString().replaceFirst("\\.md$", "");
                try {
                    profiles.add(parse(Files.readString(file, StandardCharsets.UTF_8), fallback, defaultMaxSteps));
                } catch (IOException | ConfigurationException e) {
                    LOG.log(Level.WARNING, "跳过角色文件 " + file + "：" + e.getMessage());
                }
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "无法读取角色目录 " + directory + "：" + e.getMessage());
        }
        return profiles;
    }

    private static Map<String, Object> frontMatter(String yaml) {
        try {
            Object loaded = new Yaml().load(yaml);
            if (loaded == null) {
                return Map.of();
            }
            if (loaded instanceof Map<?, ?> map) {
                return map.entrySet().stream().collect(Collectors.toMap(e -> String.valueOf(e.getKey()), Map.Entry::getValue));
            }
            throw new ConfigurationException("front matter 必须是键值对");
        } catch (YAMLException e) {
            throw new ConfigurationException("front matter 不是合法的 YAML：" + e.getMessage(), e);
        }
    }

    private static String string(Map<String, Object> meta, String key, String fallback) {
        Object value = meta.get(key);
        return value == null || String.valueOf(value).isBlank() ? fallback : String.valueOf(value).strip();
    }

    private static Set<String> names(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Collection<?> items) {
            return items.stream().map(String::valueOf).collect(Collectors.toSet());
        }
        return Stream.of(String.valueOf(value).split("[,，]")).map(String::strip).filter(s -> !s.isEmpty())
            .collect(Collectors.toSet());
    }
}
```

和技能文件一样的格式：YAML front matter + 正文。`tools` 和 `disallowedTools` 支持列表和逗号分隔两种写法。单个文件出错跳过并记录日志。

#### `AgentLoopSettings`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopSettings.java
package com.pubbge.liharness.plugins.agentloop;

import java.util.List;

/**
 * agent-loop 插件的配置。
 *
 * @param defaultMaxSteps    角色文件未指定 maxSteps 时的单回合最大步数
 * @param profileDirectories 角色文件目录；为空时使用插件数据目录下的 {@code agents/}
 */
record AgentLoopSettings(Integer defaultMaxSteps, List<String> profileDirectories) {

    static final int MAX_STEPS = 50;

    int maxSteps() {
        return defaultMaxSteps == null || defaultMaxSteps <= 0 ? MAX_STEPS : defaultMaxSteps;
    }
}
```

#### `AgentLoop`

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
@@ -1,10 +1,12 @@
 package com.pubbge.liharness.plugins.agentloop;
 
 import com.pubbge.liharness.agent.Agent;
+import com.pubbge.liharness.agent.AgentProfile;
+import com.pubbge.liharness.agent.AgentResult;
 import com.pubbge.liharness.agent.AgentRun;
+import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.guard.ContentGuard;
 import com.pubbge.liharness.kernel.Extensions;
-import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.llm.ChatChunk;
 import com.pubbge.liharness.llm.ChatRequest;
 import com.pubbge.liharness.llm.ChatResponse;
@@ -13,17 +15,16 @@
 import com.pubbge.liharness.llm.ModelCatalog;
 import com.pubbge.liharness.llm.ResolvedModel;
 import com.pubbge.liharness.llm.Tokens;
+import com.pubbge.liharness.llm.ToolCall;
+import com.pubbge.liharness.llm.ToolSpec;
 import com.pubbge.liharness.prompt.PromptContext;
 import com.pubbge.liharness.prompt.SystemPromptAssembler;
-import com.pubbge.liharness.llm.ToolCall;
-import com.pubbge.liharness.llm.ToolSpec;
 import com.pubbge.liharness.session.ContextUsage;
 import com.pubbge.liharness.session.LiveUpdate;
 import com.pubbge.liharness.session.Session;
 import com.pubbge.liharness.session.SessionEvent;
 import com.pubbge.liharness.session.TurnOutcome;
 import com.pubbge.liharness.tool.ToolContext;
-import com.pubbge.liharness.tool.ToolFilter;
 import com.pubbge.liharness.tool.ToolInvoker;
 import com.pubbge.liharness.tool.ToolResult;
 import java.nio.file.Path;
@@ -32,7 +33,7 @@
 import java.util.Optional;
 
 /**
- * 通用的对话 Agent：调用模型 → 执行它要求的工具 → 把结果追加进会话 → 再调用模型，
+ * 按一份 {@link AgentProfile} 运行的 Agent：调用模型 → 执行它要求的工具 → 把结果追加进会话 → 再调用模型，
  * 直到模型不再要求调用工具、达到最大步数或被取消。
  *
  * <p>无状态：每一步都从会话日志投影出消息，同一实例可以同时服务多个会话。
@@ -42,15 +43,15 @@
 
     static final String OUTPUT_REPLACED = "（输出守卫）该回答命中了敏感规则，已被替换。";
 
-    private final int maxSteps;
+    private final AgentProfile profile;
     private final ModelCatalog models;
     private final ToolInvoker tools;
     private final SystemPromptAssembler prompts;
     private final Extensions<ContentGuard> guards;
 
-    AgentLoop(int maxSteps, ModelCatalog models, ToolInvoker tools, SystemPromptAssembler prompts,
+    AgentLoop(AgentProfile profile, ModelCatalog models, ToolInvoker tools, SystemPromptAssembler prompts,
             Extensions<ContentGuard> guards) {
-        this.maxSteps = maxSteps;
+        this.profile = profile;
         this.models = models;
         this.tools = tools;
         this.prompts = prompts;
@@ -59,22 +60,23 @@
 
     @Override
     public String name() {
-        return "default";
+        return profile.name();
     }
 
     @Override
     public String description() {
-        return "通用助手：对话、调用工具完成任务";
+        return profile.description();
     }
 
     @Override
     public void run(AgentRun run) {
         Session session = run.session();
-        ResolvedModel model = models.resolve(models.defaultModel());
-        for (int step = 1; step <= maxSteps; step++) {
+        ResolvedModel model = models.resolve(profile.model() == null ? models.defaultModel() : profile.model());
+        for (int step = 1; step <= profile.maxSteps(); step++) {
             run.cancel().throwIfCancelled();
-            String system = prompts.assemble(new PromptContext(name(), "", run.workspace(), session, run.input()));
-            List<ToolSpec> specs = tools.specs(ToolFilter.ALL);
+            String system = prompts.assemble(new PromptContext(name(), profile.instructions(), run.workspace(), session,
+                run.input()));
+            List<ToolSpec> specs = tools.specs(profile.tools());
             List<Message> messages = session.messages();
             ChatRequest request = new ChatRequest(system, messages, specs, model.info().maxOutputTokens());
             session.append(new SessionEvent.ModelCalled(step, model.id().toString(), measure(system, specs, messages)), name());
@@ -95,14 +97,14 @@
             }
         }
         run.endWith(TurnOutcome.MAX_STEPS,
-            "已达到单回合最大步数 " + maxSteps + "，回合被中止。可以回复“继续”让它接着做。");
+            "已达到单回合最大步数 " + profile.maxSteps() + "，回合被中止。可以回复“继续”让它接着做。");
     }
 
     private void runTool(AgentRun run, ToolCall call) {
         Session session = run.session();
         session.publish(new LiveUpdate.ToolCallStarted(call.id(), call.name(), call.arguments()));
         long start = System.nanoTime();
-        ToolResult result = tools.invoke(call, ToolFilter.ALL, new LoopToolContext(run, call.id()));
+        ToolResult result = tools.invoke(call, profile.tools(), new LoopToolContext(run, call.id()));
         session.append(new SessionEvent.ToolCallFinished(call.id(), call.name(), result,
             Duration.ofNanos(System.nanoTime() - start)), name());
     }
@@ -162,7 +164,7 @@
             new ContextUsage.Part(assistants, assistantTokens), new ContextUsage.Part(results, resultTokens));
     }
 
-    /** 交给工具的运行环境：进度推给界面。 */
+    /** 交给工具的运行环境：进度推给界面，委派交给本次运行。 */
     private record LoopToolContext(AgentRun run, String callId) implements ToolContext {
 
         @Override
@@ -189,5 +191,10 @@
         public void progress(String message) {
             run.session().publish(new LiveUpdate.ToolProgress(callId, message));
         }
+
+        @Override
+        public AgentResult delegate(String agent, String input) {
+            return run.delegate(agent, input);
+        }
     }
 }
```

所有原来写死的东西（名字、说明、步数、工具过滤、模型）都来自 `profile`。角色说明传给 `PromptContext`。`LoopToolContext.delegate` 转给本次运行。

#### `AgentLoopPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopPlugin.java
package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.AgentProfile;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.prompt.SystemPromptAssembler;
import com.pubbge.liharness.tool.ToolFilter;
import com.pubbge.liharness.tool.ToolInvoker;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 为每份角色定义登记一个由 {@link AgentLoop} 驱动的 Agent。
 *
 * <p>内置两个角色：通用的 {@code default}，以及供 subagent 工具使用、不能再派生子代理的 {@code subagent}。
 * 角色目录中的同名 md 文件会覆盖内置角色。
 */
public final class AgentLoopPlugin implements Plugin {

    /** 子代理的角色名。 */
    public static final String SUBAGENT = "subagent";

    private static final String SUBAGENT_INSTRUCTIONS = """
        你是主代理派出的子代理，在独立的上下文里完成一个可以独立收敛的子任务。
        专注任务本身，需要事实时调用工具。完成后直接输出精炼的结论（不超过 200 字），
        不要寒暄、不要复述任务：你的输出会原样交还给主代理。""";

    @Override
    public String id() {
        return "agent-loop";
    }

    @Override
    public String description() {
        return "用“调用模型 → 执行工具”的循环驱动角色文件定义的 Agent";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ModelCatalog.class, ToolInvoker.class, SystemPromptAssembler.class);
    }

    @Override
    public void apply(PluginContext context) {
        AgentLoopSettings settings = context.config().bind(AgentLoopSettings.class);
        int maxSteps = settings.maxSteps();
        Map<String, AgentProfile> profiles = new LinkedHashMap<>();
        for (AgentProfile builtin : builtins(maxSteps)) {
            profiles.put(builtin.name(), builtin);
        }
        for (Path directory : directories(context, settings)) {
            AgentProfileFile.loadDirectory(directory, maxSteps).forEach(p -> profiles.put(p.name(), p));
        }
        ModelCatalog models = context.service(ModelCatalog.class);
        ToolInvoker tools = context.service(ToolInvoker.class);
        SystemPromptAssembler prompts = context.service(SystemPromptAssembler.class);
        var guards = context.extensions(ExtensionPoints.CONTENT_GUARD);
        for (AgentProfile profile : profiles.values()) {
            context.register(ExtensionPoints.AGENT, new AgentLoop(profile, models, tools, prompts, guards));
        }
    }

    private static List<AgentProfile> builtins(int maxSteps) {
        return List.of(
            new AgentProfile("default", "通用助手：对话、调用工具完成任务", null, ToolFilter.ALL, "", maxSteps),
            new AgentProfile(SUBAGENT, "在独立上下文中完成一个子任务，只交回结论", null,
                ToolFilter.except(Set.of(SUBAGENT)), SUBAGENT_INSTRUCTIONS, Math.min(16, maxSteps)));
    }

    private static List<Path> directories(PluginContext context, AgentLoopSettings settings) {
        if (settings.profileDirectories() == null || settings.profileDirectories().isEmpty()) {
            return List.of(context.dataDirectory().resolve("agents"));
        }
        return settings.profileDirectories().stream()
            .map(dir -> Path.of(dir.startsWith("~/") ? System.getProperty("user.home") + dir.substring(1) : dir))
            .toList();
    }
}
```

- 两个内置角色：`default` 和 `subagent`（最多 16 步、不能再派子代理）。
- 角色目录默认是插件数据目录下的 `agents/`，可以在配置里改成别的目录（支持 `~`）。
- 同名的角色文件覆盖内置角色：想改 `default` 的行为，放一个 `default.md` 就行。
- 修改角色文件后，重新启用 `agent-loop` 插件即可生效。

### 4. `plugins/prompt`：角色说明段落

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/prompt/InstructionsSection.java
package com.pubbge.liharness.plugins.prompt;

import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import java.util.Optional;

/** 当前 Agent 角色文件中的说明。没有说明时不输出。 */
final class InstructionsSection implements PromptSection {

    @Override
    public String name() {
        return "instructions";
    }

    @Override
    public int order() {
        return 200;
    }

    @Override
    public Optional<String> render(PromptContext context) {
        return context.instructions().isBlank() ? Optional.empty() : Optional.of(context.instructions());
    }
}
```

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/prompt/BasePromptPlugin.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/prompt/BasePromptPlugin.java
@@ -5,7 +5,7 @@
 import com.pubbge.liharness.kernel.PluginContext;
 import java.time.Clock;
 
-/** 登记系统提示词的基础段落：身份与规则、运行环境。 */
+/** 登记系统提示词的基础段落：身份与规则、运行环境、当前 Agent 的角色说明。 */
 public final class BasePromptPlugin implements Plugin {
 
     @Override
@@ -22,5 +22,6 @@
     public void apply(PluginContext context) {
         context.register(ExtensionPoints.PROMPT_SECTION, new IdentitySection());
         context.register(ExtensionPoints.PROMPT_SECTION, new EnvironmentSection(Clock.systemDefaultZone()));
+        context.register(ExtensionPoints.PROMPT_SECTION, new InstructionsSection());
     }
 }
```

order 200：在环境和记忆之后、技能之前。

### 5. `plugins/subagent`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/subagent/SubagentTool.java
package com.pubbge.liharness.plugins.subagent;

import com.pubbge.liharness.agent.AgentResult;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;

/**
 * 把任务委派给名为 {@value #AGENT} 的 Agent。子代理的中间过程留在子会话里，主会话只拿到结论，
 * 避免大量中间观察挤占主上下文。子代理自身不能再使用本工具，由它的角色定义保证。
 */
final class SubagentTool implements Tool {

    static final String AGENT = "subagent";

    @Override
    public String name() {
        return "subagent";
    }

    @Override
    public String description() {
        return "把一个可以独立完成的子任务（调研、比较、深挖某个话题）派给子代理，在独立的上下文中执行，只交回精炼的结论。"
            + "需要多步检索或大量中间观察的任务使用它。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"task":{"type":"string","description":"子任务描述，必须自包含：子代理看不到主对话"}},"required":["task"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        String task = arguments.string("task").strip();
        if (task.isEmpty()) {
            return ToolResult.error("task 不能为空");
        }
        context.progress("子代理执行中…");
        AgentResult result = context.delegate(AGENT, task);
        if (!result.succeeded()) {
            return ToolResult.error("子代理没有完成：" + result.error());
        }
        return ToolResult.ok("【子代理结论】" + result.text());
    }
}
```

工具说明里强调"task 必须自包含：子代理看不到主对话"。这是委派最容易犯的错：模型以为子代理知道前面聊了什么。

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/subagent/SubagentPlugin.java
package com.pubbge.liharness.plugins.subagent;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记 subagent 工具：把子任务派给名为 subagent 的 Agent，在独立的子会话里完成。 */
public final class SubagentPlugin implements Plugin {

    @Override
    public String id() {
        return "subagent";
    }

    @Override
    public String description() {
        return "把可独立完成的子任务派给子代理，主上下文只保留结论";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new SubagentTool());
    }
}
```

`BuiltinPlugins`：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
@@ -13,6 +13,7 @@
 import com.pubbge.liharness.plugins.prompt.BasePromptPlugin;
 import com.pubbge.liharness.plugins.shell.ShellPlugin;
 import com.pubbge.liharness.plugins.skills.SkillsPlugin;
+import com.pubbge.liharness.plugins.subagent.SubagentPlugin;
 import com.pubbge.liharness.plugins.time.TimePlugin;
 import com.pubbge.liharness.plugins.todo.TodoPlugin;
 import com.pubbge.liharness.plugins.weather.WeatherPlugin;
@@ -39,6 +40,7 @@
             new WebPlugin(),
             new MemoryPlugin(),
             new TodoPlugin(),
+            new SubagentPlugin(),
             new SkillsPlugin(),
             new CompactionPlugin(),
             new BasePromptPlugin(),
```

### 6. `server/ControlController`

加上 `GET /api/agents`：

```diff
--- a/backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ControlController.java
+++ b/backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ControlController.java
@@ -23,7 +23,7 @@
 import org.springframework.web.bind.annotation.RequestParam;
 import org.springframework.web.bind.annotation.RestController;
 
-/** 观测面板与各种开关：面板状态、插件、工具禁用、人工审批。 */
+/** 观测面板与各种开关：面板状态、插件、Agent、工具禁用、人工审批。 */
 @RestController
 class ControlController {
 
@@ -68,6 +68,14 @@
         return request.enabled() ? harness.plugins().enable(id) : harness.plugins().disable(id);
     }
 
+    @GetMapping("/api/agents")
+    List<AgentView> agents() {
+        return harness.agents().all().stream()
+            .map(agent -> new AgentView(agent.name(), agent.description(), harness.turns().missingDependencies(agent)))
+            .sorted((a, b) -> a.name().equals("default") ? -1 : b.name().equals("default") ? 1 : a.name().compareTo(b.name()))
+            .toList();
+    }
+
     /** 禁用或恢复一个工具。禁用后模型仍能看到它，但调用会被工具守卫拒绝。 */
     @PutMapping("/api/tools/{name}")
     ResponseEntity<Void> setToolEnabled(@PathVariable String name, @RequestBody Switch request) {
@@ -106,6 +114,9 @@
     record Switch(boolean enabled) {
     }
 
+    record AgentView(String name, String description, List<String> missingDependencies) {
+    }
+
     record Decision(boolean approved, boolean trustSession) {
     }
 }
```

`default` 排在最前面，其余按名字排序。

## 前端改动

无。委派在时序图里显示为一段独立的泳道，工具卡片显示子代理的进度。

## 验证

### 子代理

用 Mock 模型，说"帮我调研一下北京天气适不适合办运动会"：

- 工具卡片 `subagent` 显示"子代理执行中…"；
- 时序图里出现委派；
- 主对话里只有结论；
- 数据目录的会话文件比会话列表多一个（子会话）。

### 角色文件

在 `~/.liharness-dev/plugins/agent-loop/agents/reviewer.md` 写入：

```markdown
---
name: reviewer
description: 评审代码改动，只读不写
tools: [fs_read, fs_grep, fs_glob]
maxSteps: 5
---
你是一名严格的代码评审者。先通读改动涉及的文件，再按"正确性 → 可维护性 → 风格"给出意见，每条意见给出文件和行号。
```

重新启用 `agent-loop` 插件（或者重启），然后：

```bash
H="Authorization: Bearer dev-token"
curl -s http://127.0.0.1:8765/api/agents -H "$H"
# 多了 reviewer

curl -s -X POST http://127.0.0.1:8765/api/sessions/<会话 id>/turns -H "$H" -H "Content-Type: application/json" \
  -d '{"input":"看看工作区里的代码有什么问题","agent":"reviewer"}'
```

用真实模型时，它只能调用三个只读工具；系统提示词里有它的角色说明。

### 组合（可选）

写一个小插件试试 `Agents.sequence`：

```java
public final class TeamPlugin implements Plugin {
    @Override public String id() { return "team"; }
    @Override public void apply(PluginContext context) {
        context.register(ExtensionPoints.AGENT,
            Agents.sequence("team", "先调研再评审", "subagent", "reviewer"));
    }
}
```

加进 `BuiltinPlugins`，用 `agent: "team"` 发起回合。删掉 `reviewer.md` 并重新加载后，`/api/agents` 显示 `team` 缺少 `reviewer`，用它发起回合返回 422。

## 常见问题

**子代理一直调用 `subagent`，无限递归。** 检查内置的 `subagent` 角色是否用 `ToolFilter.except(Set.of(SUBAGENT))` 禁用了这个工具。

**角色文件没生效。** 文件放在 `agents/` 目录下、扩展名是 `.md`；front matter 写错时日志里有"跳过角色文件"的警告。

## 小结

Agent 被拆成了"角色（数据）"和"驱动（代码）"：大多数 Agent 只是一份 md 文件；委派在独立的子会话里执行，复用了全部已有的机制；组合和自定义编排都只是实现 `Agent` 接口。

最后一个能力：接入外部的工具生态。→ [第 16 章](16-mcp.md)：MCP。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[14 上下文压缩](14-compaction.md) · 下一章：[16 MCP：接入外部工具](16-mcp.md)
<!-- nav:end -->
