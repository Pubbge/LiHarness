# 07 会话事件日志与 Agent

## 本章目标

把对话从前端挪到后端，并且换一种完全不同的方式来保存它：**会话 = 一份只追加的事件日志**。同时引入 **Agent** 作为扩展点，由它来"跑一个回合"。

做完之后，界面换成完整版：左边是会话列表，中间是对话，右边是观测面板。可以新建多个会话、在会话之间切换、重命名、删除、清空；刷新页面（Ctrl+R）对话还在；回答过程中切到别的会话再切回来，输出接着显示；右边的执行时序图画出每一个回合的事件。

（重启应用后会话会消失：现在的存储是内存里的。[第 09 章](09-jsonl-store.md)换成磁盘存储。）

## 为什么要把对话挪到后端

目前前端保存对话，每次把完整历史发给后端。这在前几章够用，但接下来马上就不行了：

- **[第 08 章](08-tools.md)的工具调用**：模型说"我要调用 `get_time`"，后端执行工具，把结果交回模型，模型再回答。这一来一回发生在后端，中间的消息（工具调用、工具结果）前端根本不知道，下一轮也就没法正确地发回来。
- **刷新页面就丢失**；同一个会话不能在两个窗口里看。
- **后面的上下文压缩、记忆、技能**都需要后端掌握完整的历史。

## 设计

### 会话是一份事件日志

最直接的想法是后端存一个 `List<Message>`。但一次回答里发生的事远不止消息：开始了一个回合、调用了哪个模型、上下文多大、调用了什么工具、用了多久、被守卫拦截、等待审批、被用户停止、回合以什么结局结束……这些界面都要显示，模型却只需要其中一部分。

我们的做法：**会话只保存发生过的事件，按顺序追加，永远不修改。** 其他一切都从这份日志推导出来：

```mermaid
flowchart LR
    Log["会话事件日志<br/>TurnStarted<br/>UserMessage<br/>ModelCalled<br/>AssistantMessage<br/>TurnFinished<br/>..."]
    Log -- "投影 MessageProjection" --> Msgs["发给模型的消息"]
    Log -- "SSE 推送" --> UI["界面：对话、时序图"]
    Log -- "SessionStore" --> Store["存储（内存 / 磁盘）"]
```

这就是**事件溯源**（Event Sourcing）的思想。好处：

- **一处写入，多处读取，永远一致。** 模型看到什么、界面显示什么、存储里有什么，都来自同一份日志，不可能出现"界面显示了但模型不知道"。
- **只追加，崩溃安全。** 写到一半崩溃，最多丢最后一条，不会把前面的内容写坏。
- **断线续传很简单。** 每条事件有一个连续的序号，前端重连时告诉后端"我收到第几条了"，后端从下一条开始推。
- **新功能只需要新的"读法"。** 想统计 token 用量、画时序图、做压缩，都是在同一份日志上换一种投影方式，不需要改存储结构。

### 事件 vs 实时进度

模型逐字输出的每一个片段要不要记进日志？不要。一个回答几百个片段，记下来日志会膨胀几百倍，而这些片段拼起来就是最后那条 `AssistantMessage`。

所以有两种东西：

| | `SessionEvent`（事件） | `LiveUpdate`（实时进度） |
|---|---|---|
| 例子 | `UserMessage`、`AssistantMessage`、`TurnFinished` | 正文片段、思考片段 |
| 持久化 | 是 | 否 |
| 有序号 | 是 | 否 |
| 推给谁 | 所有订阅者，断线重连后补发 | 只推给当时在线的订阅者 |

前端收到片段时先显示成"草稿"；对应的 `AssistantMessage` 到达后，用正式内容替换草稿。

### 本章的事件

| 事件 | 何时追加 |
|---|---|
| `TurnStarted(turnId, agent)` | 回合开始 |
| `UserMessage(text)` | 紧跟在回合开始之后 |
| `ModelCalled(step, model, context)` | 即将调用模型，记录这次调用的上下文构成（多少条消息、大约多少 token） |
| `AssistantMessage(text, reasoning, toolCalls, usage, model)` | 模型说完一次 |
| `TurnFinished(turnId, outcome, error, usage)` | 回合结束，每个 `TurnStarted` 恰好对应一个 |
| `HistoryCleared()` | 用户清空对话 |
| `Renamed(title)` | 用户重命名 |

注意 `AssistantMessage` 里已经有 `toolCalls` 字段，虽然这一章它永远是空列表。**落盘的事件格式应该尽早定下来**：一旦有了持久化的会话文件，事件的字段只能增加不能修改，否则旧文件读不回来。工具调用是模型回复的固有组成部分，现在就把它放进结构里。

### 投影：从日志得到模型消息

`Session.messages()` 把日志投影成发给模型的消息列表：

- 找到最后一次 `HistoryCleared`，之前的全部忽略；
- `UserMessage` → 用户消息；`AssistantMessage` → 助手消息（文本为空的跳过：回合在模型说话之前就被停止了）；
- 其余事件不产生消息。

### Agent：谁来跑一个回合

一个回合要做的事情是："把历史投影成消息 → 调用模型 → 把回答追加进会话"。下一章会变成"调用模型 → 执行工具 → 再调用模型……"的循环；再往后还会有"把任务交给另一个 Agent""先规划再执行再评审"……这些都是不同的**驱动方式**。

所以"怎么跑一个回合"不应该写死在内核里，而是一个扩展点：

```java
public interface Agent extends Extension {
    String description();
    void run(AgentRun run);
}
```

内核负责回合的"外壳"：追加 `TurnStarted` 和 `UserMessage`、调用 Agent、处理取消和异常、追加 `TurnFinished`。Agent 只负责"中间"：调用模型、追加回答。

`AgentRun` 是内核交给 Agent 的运行环境：回合 id、所在的会话、用户输入、取消令牌，以及 `endWith(outcome, reason)` 用来说明"没有正常完成"（比如回答被截断）。

本章只有一个 Agent `default`，由 `agent-loop` 插件注册。

### 回合的调度：`TurnRunner`

```mermaid
sequenceDiagram
    participant UI as 前端
    participant TC as TurnController
    participant TR as TurnRunner
    participant TE as TurnExecution
    participant AG as Agent（default）
    participant S as Session
    UI->>TC: POST /api/sessions/{id}/turns
    TC->>TR: start(sessionId, "default", input)
    TR-->>UI: 202 {turnId}
    TR->>TE: 在回合线程池上执行
    TE->>S: TurnStarted、UserMessage
    TE->>AG: run(AgentRun)
    AG->>S: ModelCalled、实时片段、AssistantMessage
    TE->>S: TurnFinished
    S-->>UI: 每条事件通过 SSE 推送
```

和[第 04 章](04-cancel-and-errors.md)最大的区别：**发起回合的请求立即返回**，只返回一个回合 id。回合的全部过程都写进会话，前端通过一条长期订阅的 SSE 连接（`GET /api/sessions/{id}/events`）看到。发起和观看解耦了：

- 回合在后端独立运行，前端断开不影响它（刷新页面后重新订阅，接着看）；
- 一个会话可以有多个观看者；
- 同一个会话同一时刻只能有一个回合（重复发起返回 409）。

回合线程池从 Spring 的配置类挪进了 `Harness`：它属于内核，不属于 HTTP 层。

### 会话存储是一个服务

内核提供 `Sessions`（创建、查找、列出、删除会话），但**会话存在哪里**由插件决定：插件以服务的形式提供 `SessionStore`（只负责存取）。这一章是内存存储 `memory-store`，[第 09 章](09-jsonl-store.md)换成磁盘存储，内核和其他插件都不用改。

### 订阅：不丢不重

`SessionEventStreams` 处理一条 SSE 连接，要解决一个经典的竞态：

1. 前端请求"给我第 5 条之后的事件"；
2. 后端先读出历史（第 6～10 条）准备发送；
3. 就在这时，回合线程追加了第 11 条。

如果先读历史再订阅，第 11 条可能在两步之间漏掉；如果先订阅再读历史，第 11 条可能既在历史里又在订阅里，发两次。

解决办法：**先订阅（新事件先进队列，暂不发送），再发历史，然后放开队列，并且按序号去重**——只发序号大于"已发送的最大序号"的事件。这样既不丢也不重。

还有两个细节：

- 订阅的监听器运行在追加事件的线程上，并且此时持有会话的锁。如果在监听器里直接写网络，一个慢客户端就会卡住整个回合。所以监听器只入队，**所有发送都在一个调度线程上串行执行**。
- 每 15 秒发送一条注释行（`: ping`）作为心跳：既让中间的代理不至于因为空闲断开连接，也让后端及时发现已经断开的客户端（发送失败）。

## 跟着写

### 1. `api/llm/ToolCall`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ToolCall.java
package com.pubbge.liharness.llm;

import java.util.Objects;

/**
 * 模型发起的一次工具调用。
 *
 * @param id        模型给出的调用 id，工具结果靠它与调用对应
 * @param name      工具名
 * @param arguments JSON 对象形式的参数，原样保留模型的输出，可能不合法
 */
public record ToolCall(String id, String name, String arguments) {

    public ToolCall {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        arguments = arguments == null || arguments.isBlank() ? "{}" : arguments;
    }
}
```

`AssistantMessage` 的字段要用到它。[第 08 章](08-tools.md)才会真正产生工具调用。

### 2. `api/session`

#### `SessionEvent`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
package com.pubbge.liharness.session;

import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.ToolCall;
import java.util.List;

/**
 * 会话日志中的一条事件。会话日志只追加、不修改，是会话状态的唯一来源：
 * 发给模型的消息、界面上的对话与执行时序、持久化文件都由它推导出来。
 *
 * <p>新增事件类型时，要同时决定它如何投影成模型消息（见 {@link Session#messages()}）。
 */
public sealed interface SessionEvent {

    record TurnStarted(String turnId, String agent) implements SessionEvent {
    }

    record UserMessage(String text) implements SessionEvent {
    }

    /** 即将调用模型。记录本次调用的上下文构成，供观测使用。 */
    record ModelCalled(int step, String model, ContextUsage context) implements SessionEvent {
    }

    /** 模型的一次回复。 */
    record AssistantMessage(String text, String reasoning, List<ToolCall> toolCalls, TokenUsage usage, String model)
            implements SessionEvent {

        public AssistantMessage {
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        }
    }

    /** 回合结束。每个 {@link TurnStarted} 都恰好对应一个这条事件。 */
    record TurnFinished(String turnId, TurnOutcome outcome, String error, TokenUsage usage) implements SessionEvent {
    }

    /** 用户清空了对话。之前的内容不再发给模型，也不再显示。 */
    record HistoryCleared() implements SessionEvent {
    }

    record Renamed(String title) implements SessionEvent {
    }
}
```

sealed interface 加嵌套 record，和 `ChatChunk` 一样的写法。注释里提醒：新增事件类型时要决定它怎么投影成模型消息。

#### `SessionEntry`、`SessionInfo`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEntry.java
package com.pubbge.liharness.session;

import java.time.Instant;

/**
 * 会话日志中的一条记录：事件加上它在日志里的位置。
 *
 * @param sequence 在会话内从 1 开始连续递增
 * @param agent    产生这条事件的 Agent 名；用户消息为 null
 */
public record SessionEntry(String sessionId, long sequence, Instant at, String agent, SessionEvent event) {
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionInfo.java
package com.pubbge.liharness.session;

import java.time.Instant;

/**
 * 会话的元信息。
 *
 * @param parentId 子会话的父会话；顶层会话为 null
 */
public record SessionInfo(String id, String parentId, Instant createdAt) {
}
```

事件本身不带序号和时间，由日志在追加时包上一层 `SessionEntry`。`agent` 记录这条事件是哪个 Agent 产生的，用户消息为 null。`SessionInfo.parentId` [第 15 章](15-agents.md)委派子 Agent 时使用。

#### `LiveUpdate`、`LiveEntry`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/LiveUpdate.java
package com.pubbge.liharness.session;

/** 回合进行中的实时进度，只推送给在线订阅者，不写入会话日志。完整内容最终会以 {@link SessionEvent} 落盘。 */
public sealed interface LiveUpdate {

    record TextDelta(String text) implements LiveUpdate {
    }

    record ReasoningDelta(String text) implements LiveUpdate {
    }
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/LiveEntry.java
package com.pubbge.liharness.session;

/** 发布到事件总线上的一条实时进度。 */
public record LiveEntry(String sessionId, LiveUpdate update) {
}
```

#### `ContextUsage`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/ContextUsage.java
package com.pubbge.liharness.session;

/**
 * 一次模型调用的上下文构成，按来源拆账。token 数为估算值，用于观察各部分的占比。
 *
 * @param systemPrompt 系统提示词，包括技能注入
 * @param tools        工具定义
 */
public record ContextUsage(Part systemPrompt, Part tools, Part user, Part assistant, Part toolResults) {

    public long totalTokens() {
        return systemPrompt.tokens() + tools.tokens() + user.tokens() + assistant.tokens() + toolResults.tokens();
    }

    /** 一类内容的条数与 token 数。 */
    public record Part(int count, long tokens) {

        public static final Part EMPTY = new Part(0, 0);
    }
}
```

一次模型调用的上下文按来源拆账：系统提示词、工具定义、用户消息、助手消息、工具结果各占多少。观测面板用它画上下文构成。这一章只有用户和助手两部分有数据。

#### `TurnOutcome`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/TurnOutcome.java
package com.pubbge.liharness.session;

/** 一个回合的结局。 */
public enum TurnOutcome {
    COMPLETED,
    CANCELLED,
    FAILED,
    /** 模型输出被截断。 */
    MAX_TOKENS
}
```

#### `Session`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/Session.java
package com.pubbge.liharness.session;

import com.pubbge.liharness.llm.Message;
import java.util.List;

/** 一个会话。线程安全；同一时刻只应有一个回合在追加事件。 */
public interface Session {

    SessionInfo info();

    /** 全部记录的快照。 */
    List<SessionEntry> entries();

    /**
     * 追加一条事件：先持久化，再以 {@link SessionEntry} 发布到事件总线。
     *
     * @param agent 产生事件的 Agent 名；用户消息传 null
     */
    SessionEntry append(SessionEvent event, String agent);

    /** 发布一条实时进度，不持久化。 */
    void publish(LiveUpdate update);

    /** 由会话日志投影出的模型消息。 */
    List<Message> messages();
}
```

`append` 的注释写明顺序："先持久化，再发布"。如果先发布后持久化，订阅者可能看到一条随后因为写盘失败而不存在的事件。

#### `Sessions`、`SessionSummary`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/Sessions.java
package com.pubbge.liharness.session;

import java.util.List;
import java.util.Optional;

/** 会话的入口。由内核提供，底层存储由 {@link SessionStore} 服务决定。 */
public interface Sessions {

    Session create();

    Session createChild(String parentId);

    Optional<Session> find(String id);

    /** 顶层会话，按最近更新时间从新到旧排列。子会话不在其中。 */
    List<SessionSummary> list();

    /** 删除会话及其全部子会话。会话不存在时无效果。 */
    void delete(String id);
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionSummary.java
package com.pubbge.liharness.session;

import java.time.Instant;

/**
 * 会话列表中的一项。
 *
 * @param title 用户改过的标题，否则取第一条用户消息的开头
 */
public record SessionSummary(String id, String title, Instant createdAt, Instant updatedAt) {
}
```

#### `SessionStore`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionStore.java
package com.pubbge.liharness.session;

import java.util.List;

/**
 * 会话的持久化，以服务的形式由插件提供。只负责存取，不负责发布和投影。
 *
 * <p>实现必须线程安全，并保证同一会话的记录按追加顺序读回。
 */
public interface SessionStore {

    void create(SessionInfo info);

    void append(SessionEntry entry);

    List<SessionInfo> list();

    /** 会话不存在时返回空列表。 */
    List<SessionEntry> load(String sessionId);

    void delete(String sessionId);
}
```

存储接口刻意做得很"笨"：只有存和取，不负责发布、投影、缓存。实现一个新的存储（SQLite、远程数据库）只需要实现这五个方法。

### 3. `api/agent` 与 `api/observe`

#### `Agent`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/agent/Agent.java
package com.pubbge.liharness.agent;

import com.pubbge.liharness.kernel.Extension;

/**
 * 可以在会话中选用的 Agent。名字全局唯一。
 *
 * <p>实现必须线程安全：同一实例会同时服务多个会话。每次运行的状态都应放在 {@link #run} 的局部变量里。
 */
public interface Agent extends Extension {

    /** 给界面看的一句话说明。 */
    String description();

    /**
     * 在 {@link AgentRun#session()} 中跑一个回合，过程以事件形式追加到会话日志。
     *
     * <p>抛出的异常会让回合以 FAILED 结束；取消时应抛出 {@link com.pubbge.liharness.cancel.CancelledException}。
     */
    void run(AgentRun run);
}
```

"实现必须线程安全，每次运行的状态放在局部变量里"：Agent 是注册在扩展点上的单例，多个会话同时提问时，同一个实例的 `run` 会被并发调用。

#### `AgentRun`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/agent/AgentRun.java
package com.pubbge.liharness.agent;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.TurnOutcome;

/** 一次 Agent 运行的上下文，由内核创建。 */
public interface AgentRun {

    String turnId();

    /** 本次运行所在的会话。用户输入已经作为第一条事件追加进去。 */
    Session session();

    String input();

    CancellationToken cancel();

    /**
     * 说明本次运行没有正常完成的原因，例如回答被截断。{@link Agent#run} 正常返回而没有调用本方法时，结局为 COMPLETED。
     *
     * @param reason 展示给用户的说明
     */
    void endWith(TurnOutcome outcome, String reason);
}
```

#### `Inspector`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/observe/Inspector.java
package com.pubbge.liharness.observe;

import com.pubbge.liharness.kernel.Extension;

/**
 * 为界面的观测面板提供一块数据，例如记忆、待办、技能、MCP 连接状态。
 * {@link #name()} 是面板中这一块的标识，返回值会被序列化为 JSON 原样交给前端。
 */
public interface Inspector extends Extension {

    /**
     * @param sessionId 当前查看的会话；没有打开任何会话时为 null
     */
    Object inspect(String sessionId);
}
```

观测面板上的每一块数据（记忆、待办、技能、MCP 状态……）由一个 `Inspector` 提供。现在还没有任何 Inspector，后面的插件会陆续注册。

#### `ExtensionPoints`

加上 `INSPECTOR` 和 `AGENT`：

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
package com.pubbge.liharness.kernel;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.observe.Inspector;

/** 内核定义的扩展点。 */
public final class ExtensionPoints {

    /** 模型服务商。名字即 {@code ModelId} 的服务商部分。 */
    public static final ExtensionPoint<ModelProvider> MODEL_PROVIDER =
        ExtensionPoint.of("model-provider", ModelProvider.class);

    /** 观测面板的数据来源。 */
    public static final ExtensionPoint<Inspector> INSPECTOR = ExtensionPoint.of("inspector", Inspector.class);

    /** 可以在会话中选用的 Agent。 */
    public static final ExtensionPoint<Agent> AGENT = ExtensionPoint.of("agent", Agent.class);

    private ExtensionPoints() {
    }
}
```

### 4. `runtime/session`

#### `EventSourcedSession`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/session/EventSourcedSession.java
package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.runtime.kernel.EventBus;
import com.pubbge.liharness.session.LiveEntry;
import com.pubbge.liharness.session.LiveUpdate;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.SessionInfo;
import com.pubbge.liharness.session.SessionStore;
import com.pubbge.liharness.session.SessionSummary;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 以事件日志为唯一状态的会话。内存里缓存全部记录，追加时同步写入 {@link SessionStore}。
 *
 * <p>追加和发布在同一把锁内完成，订阅者收到记录的顺序与日志顺序一致。
 */
final class EventSourcedSession implements Session {

    static final String UNTITLED = "新对话";
    private static final int TITLE_LENGTH = 24;

    private final SessionInfo info;
    private final SessionStore store;
    private final EventBus events;
    private final Clock clock;
    private final List<SessionEntry> entries;

    EventSourcedSession(SessionInfo info, List<SessionEntry> loaded, SessionStore store, EventBus events,
            Clock clock) {
        this.info = info;
        this.store = store;
        this.events = events;
        this.clock = clock;
        this.entries = new ArrayList<>(loaded);
    }

    @Override
    public SessionInfo info() {
        return info;
    }

    @Override
    public synchronized List<SessionEntry> entries() {
        return List.copyOf(entries);
    }

    @Override
    public synchronized SessionEntry append(SessionEvent event, String agent) {
        SessionEntry entry = new SessionEntry(info.id(), entries.size() + 1L, Instant.now(clock), agent, event);
        store.append(entry);
        entries.add(entry);
        events.publish(entry);
        return entry;
    }

    @Override
    public void publish(LiveUpdate update) {
        events.publish(new LiveEntry(info.id(), update));
    }

    @Override
    public List<Message> messages() {
        return MessageProjection.project(entries());
    }

    synchronized SessionSummary summary() {
        String title = null;
        String firstInput = null;
        for (SessionEntry entry : entries) {
            if (entry.event() instanceof SessionEvent.Renamed renamed) {
                title = renamed.title();
            } else if (firstInput == null && entry.event() instanceof SessionEvent.UserMessage user) {
                firstInput = user.text();
            }
        }
        if (title == null) {
            title = firstInput == null ? UNTITLED : abbreviate(firstInput);
        }
        Instant updated = entries.isEmpty() ? info.createdAt() : entries.get(entries.size() - 1).at();
        return new SessionSummary(info.id(), title, info.createdAt(), updated);
    }

    private static String abbreviate(String text) {
        String line = text.strip().lines().findFirst().orElse("");
        return line.isEmpty() ? UNTITLED : line.length() > TITLE_LENGTH ? line.substring(0, TITLE_LENGTH) + "…" : line;
    }
}
```

- 内存里缓存全部记录，读取不用访问存储。
- **`append` 是 `synchronized` 的，并且在锁内完成"写存储 → 加入缓存 → 发布"**：订阅者收到事件的顺序和日志顺序一定一致。代价是监听器在锁内执行，所以监听器必须快（见上面 `SessionEventStreams` 的设计）。
- 序号是 `entries.size() + 1`，在锁内计算，不会重复。
- 时间用注入的 `Clock`，测试时可以固定时间。
- `summary()` 推导会话列表上显示的标题：用户重命名过就用新标题，否则取第一条用户消息的第一行，最多 24 个字。

#### `EventSourcedSessions`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/session/EventSourcedSessions.java
package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.runtime.kernel.EventBus;
import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionInfo;
import com.pubbge.liharness.session.SessionStore;
import com.pubbge.liharness.session.SessionSummary;
import com.pubbge.liharness.session.Sessions;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内核提供的 {@link Sessions}。每次操作都取服务表里当前生效的 {@link SessionStore}，换了存储插件不需要重启；
 * 加载过的会话缓存在内存中，存储变化时清空缓存。
 */
public final class EventSourcedSessions implements Sessions {

    private final ServiceRegistry services;
    private final EventBus events;
    private final Clock clock;
    private final Map<String, EventSourcedSession> loaded = new ConcurrentHashMap<>();
    private SessionStore loadedFrom;

    public EventSourcedSessions(ServiceRegistry services, EventBus events, Clock clock) {
        this.services = services;
        this.events = events;
        this.clock = clock;
    }

    @Override
    public Session create() {
        return open(new SessionInfo(UUID.randomUUID().toString(), null, Instant.now(clock)));
    }

    @Override
    public Session createChild(String parentId) {
        return open(new SessionInfo(UUID.randomUUID().toString(), parentId, Instant.now(clock)));
    }

    @Override
    public Optional<Session> find(String id) {
        return Optional.ofNullable(load(id));
    }

    @Override
    public List<SessionSummary> list() {
        SessionStore store = store();
        return store.list().stream()
            .filter(info -> info.parentId() == null)
            .map(info -> load(info.id()))
            .filter(session -> session != null)
            .map(EventSourcedSession::summary)
            .sorted(Comparator.comparing(SessionSummary::updatedAt).reversed())
            .toList();
    }

    @Override
    public void delete(String id) {
        SessionStore store = store();
        for (SessionInfo info : store.list()) {
            if (id.equals(info.parentId())) {
                delete(info.id());
            }
        }
        store.delete(id);
        loaded.remove(id);
    }

    private Session open(SessionInfo info) {
        SessionStore store = store();
        store.create(info);
        EventSourcedSession session = new EventSourcedSession(info, List.of(), store, events, clock);
        loaded.put(info.id(), session);
        return session;
    }

    private EventSourcedSession load(String id) {
        SessionStore store = store();
        EventSourcedSession cached = loaded.get(id);
        if (cached != null) {
            return cached;
        }
        return store.list().stream()
            .filter(info -> info.id().equals(id))
            .findFirst()
            .map(info -> loaded.computeIfAbsent(id,
                key -> new EventSourcedSession(info, store.load(id), store, events, clock)))
            .orElse(null);
    }

    private synchronized SessionStore store() {
        SessionStore store = services.find(SessionStore.class)
            .orElseThrow(() -> new IllegalStateException("没有可用的会话存储，请启用一个会话存储插件"));
        if (store != loadedFrom) {
            loaded.clear();
            loadedFrom = store;
        }
        return store;
    }
}
```

- **每次操作都从服务表取当前的 `SessionStore`**，而不是在构造时保存一个。存储插件可以在运行中更换。
- 加载过的会话缓存起来（`loaded`），保证同一个会话在内存里只有一个对象，所有人追加到同一个日志上。存储换了就清空缓存。
- `computeIfAbsent` 保证并发加载同一个会话时只创建一个对象。
- 没有可用的存储时抛 `IllegalStateException`，HTTP 层映射为 409，提示用户启用一个存储插件。
- 删除会话时递归删除子会话。

#### `MessageProjection`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/session/MessageProjection.java
package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * 把会话日志投影成模型消息。
 *
 * <ul>
 *   <li>最后一次 {@link SessionEvent.HistoryCleared} 之前的内容全部忽略；</li>
 *   <li>用户消息和助手消息按顺序保留，空的助手消息（回合在模型输出之前结束）跳过。</li>
 * </ul>
 */
final class MessageProjection {

    private MessageProjection() {
    }

    static List<Message> project(List<SessionEntry> entries) {
        int start = 0;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).event() instanceof SessionEvent.HistoryCleared) {
                start = i + 1;
                break;
            }
        }
        List<Message> messages = new ArrayList<>();
        for (int i = start; i < entries.size(); i++) {
            SessionEvent event = entries.get(i).event();
            if (event instanceof SessionEvent.UserMessage user) {
                messages.add(Message.user(user.text()));
            } else if (event instanceof SessionEvent.AssistantMessage assistant && !assistant.text().isEmpty()) {
                messages.add(Message.assistant(assistant.text()));
            }
        }
        return messages;
    }
}
```

一个纯函数：输入事件列表，输出消息列表。没有任何状态，很容易测试。后面的章节会不断给它加规则（工具调用、压缩）。

### 5. `runtime/agent`：回合

#### `RunningTurn`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/RunningTurn.java
package com.pubbge.liharness.runtime.agent;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.TurnOutcome;
import java.util.concurrent.CompletableFuture;

/**
 * 正在进行的回合。
 *
 * @param outcome 回合结束时完成，不会异常完成
 */
public record RunningTurn(String turnId, String sessionId, String agent, CancellationToken cancel,
        CompletableFuture<TurnOutcome> outcome) {
}
```

`outcome` 是一个 `CompletableFuture`：需要等回合结束的调用方（比如测试）可以 `turn.outcome().get()`。

#### `SessionAgentRun`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/SessionAgentRun.java
package com.pubbge.liharness.runtime.agent;

import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.TurnOutcome;

/** 绑定到一个会话的 {@link AgentRun}。 */
final class SessionAgentRun implements AgentRun {

    private final String turnId;
    private final Session session;
    private final String input;
    private final CancellationToken cancel;
    private TurnOutcome outcome = TurnOutcome.COMPLETED;
    private String reason;

    SessionAgentRun(String turnId, Session session, String input, CancellationToken cancel) {
        this.turnId = turnId;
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
    public CancellationToken cancel() {
        return cancel;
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
}
```

#### `TurnExecution`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnExecution.java
package com.pubbge.liharness.runtime.agent;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import java.lang.System.Logger.Level;

/**
 * 在一个会话里执行一个回合：追加回合开始与用户输入 → 运行 Agent → 追加回合结束。
 *
 * <p>不抛异常：Agent 的任何结局都体现在返回值和 {@link SessionEvent.TurnFinished} 里。
 */
final class TurnExecution {

    private static final System.Logger LOG = System.getLogger(TurnExecution.class.getName());

    /** 一个回合的结果。text 是本回合最后一条助手消息，error 是非正常结束的说明。 */
    record Result(TurnOutcome outcome, String text, String error) {
    }

    Result execute(Session session, Agent agent, String turnId, String input, CancellationToken cancel) {
        long start = session.append(new SessionEvent.TurnStarted(turnId, agent.name()), agent.name()).sequence();
        session.append(new SessionEvent.UserMessage(input), null);
        TurnOutcome outcome;
        String error;
        SessionAgentRun run = new SessionAgentRun(turnId, session, input, cancel);
        try {
            cancel.throwIfCancelled();
            agent.run(run);
            outcome = run.outcome();
            error = run.reason();
        } catch (CancelledException e) {
            outcome = TurnOutcome.CANCELLED;
            error = "已停止";
        } catch (RuntimeException e) {
            outcome = TurnOutcome.FAILED;
            error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            LOG.log(Level.DEBUG, "回合 " + turnId + " 失败", e);
        }
        TokenUsage usage = TokenUsage.ZERO;
        String text = "";
        for (SessionEntry entry : session.entries()) {
            if (entry.sequence() > start && entry.event() instanceof SessionEvent.AssistantMessage message) {
                usage = message.usage() == null ? usage : usage.plus(message.usage());
                text = message.text();
            }
        }
        session.append(new SessionEvent.TurnFinished(turnId, outcome, error, usage), agent.name());
        return new Result(outcome, text, error);
    }
}
```

回合的"外壳"：

- 先追加 `TurnStarted` 和 `UserMessage`，记下回合开始的序号。
- 调用 Agent，把三种结局（正常、取消、异常）都转成 `TurnOutcome`。**不向外抛任何异常**：一个回合怎么结束，都体现在 `TurnFinished` 里。
- 回合结束时，把本回合内所有 `AssistantMessage` 的用量加起来（下一章一个回合会调用好几次模型），作为 `TurnFinished` 的总用量。
- 异常的堆栈用 DEBUG 级别记录：模型调用失败这类"预期内"的错误，消息已经写进会话、显示给用户了，不需要在日志里刷屏。

#### `TurnRunner`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/agent/TurnRunner.java
package com.pubbge.liharness.runtime.agent;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.Sessions;
import com.pubbge.liharness.session.TurnOutcome;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 启动和取消回合。一个会话同一时刻只允许一个回合，回合在 executor 上异步执行。
 *
 * <p>回合的过程全部以事件形式写入会话，调用方订阅会话事件即可看到进展。
 */
public final class TurnRunner implements AutoCloseable {

    private final Sessions sessions;
    private final Extensions<Agent> agents;
    private final ExecutorService executor;
    private final TurnExecution execution;
    private final Map<String, RunningTurn> byTurn = new ConcurrentHashMap<>();
    private final Map<String, RunningTurn> bySession = new ConcurrentHashMap<>();

    public TurnRunner(Sessions sessions, Extensions<Agent> agents, ExecutorService executor) {
        this.sessions = sessions;
        this.agents = agents;
        this.executor = executor;
        this.execution = new TurnExecution();
    }

    /**
     * @throws IllegalArgumentException 会话或 Agent 不存在
     * @throws IllegalStateException    该会话已有进行中的回合
     */
    public RunningTurn start(String sessionId, String agentName, String input) {
        Session session = sessions.find(sessionId)
            .orElseThrow(() -> new IllegalArgumentException("没有 id 为 " + sessionId + " 的会话"));
        Agent agent = agents.find(agentName)
            .orElseThrow(() -> new IllegalArgumentException("没有名为 " + agentName + " 的 Agent"));
        RunningTurn turn = new RunningTurn(UUID.randomUUID().toString(), sessionId, agentName,
            new CancellationToken(), new CompletableFuture<>());
        if (bySession.putIfAbsent(sessionId, turn) != null) {
            throw new IllegalStateException("这个会话正在回答上一个问题");
        }
        byTurn.put(turn.turnId(), turn);
        try {
            executor.execute(() -> run(session, agent, turn, input));
        } catch (RuntimeException e) {
            release(turn);
            throw e;
        }
        return turn;
    }

    /** 请求取消；回合会尽快以 CANCELLED 结束。回合不存在或已结束时返回 false。 */
    public boolean cancel(String turnId) {
        RunningTurn turn = byTurn.get(turnId);
        if (turn == null) {
            return false;
        }
        turn.cancel().cancel();
        return true;
    }

    public Optional<RunningTurn> find(String turnId) {
        return Optional.ofNullable(byTurn.get(turnId));
    }

    /** 会话中正在进行的回合。 */
    public Optional<RunningTurn> activeIn(String sessionId) {
        return Optional.ofNullable(bySession.get(sessionId));
    }

    /** 取消全部进行中的回合，最多等待 5 秒让它们结束。 */
    @Override
    public void close() {
        byTurn.values().forEach(turn -> turn.cancel().cancel());
        executor.shutdown();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run(Session session, Agent agent, RunningTurn turn, String input) {
        TurnOutcome outcome = TurnOutcome.FAILED;
        try {
            outcome = execution.execute(session, agent, turn.turnId(), input, turn.cancel()).outcome();
        } finally {
            release(turn);
            turn.outcome().complete(outcome);
        }
    }

    private void release(RunningTurn turn) {
        byTurn.remove(turn.turnId());
        bySession.remove(turn.sessionId(), turn);
    }
}
```

- 两张表：按回合 id 查（停止用），按会话 id 查（判断会话是否正在回答）。
- **`bySession.putIfAbsent` 是"占位"操作**：原子地检查并占住这个会话，两个请求同时发起，只有一个能成功。
- 提交到线程池失败（线程池已关闭）时要释放占位，否则这个会话永远处于"正在回答"。
- `release` 用 `bySession.remove(sessionId, turn)` 的两参数版本：只有当值确实是这个回合时才移除，不会误删别的回合。
- `close()` 取消所有回合，最多等 5 秒。

### 6. `runtime/Harness`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
@@ -1,5 +1,6 @@
 package com.pubbge.liharness.runtime;
 
+import com.pubbge.liharness.agent.Agent;
 import com.pubbge.liharness.kernel.Credentials;
 import com.pubbge.liharness.kernel.Extension;
 import com.pubbge.liharness.kernel.ExtensionPoint;
@@ -7,6 +8,7 @@
 import com.pubbge.liharness.kernel.Extensions;
 import com.pubbge.liharness.kernel.Plugin;
 import com.pubbge.liharness.llm.ModelCatalog;
+import com.pubbge.liharness.runtime.agent.TurnRunner;
 import com.pubbge.liharness.runtime.config.CredentialsFile;
 import com.pubbge.liharness.runtime.config.SettingsFile;
 import com.pubbge.liharness.runtime.kernel.EventBus;
@@ -14,17 +16,24 @@
 import com.pubbge.liharness.runtime.kernel.PluginHost;
 import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
 import com.pubbge.liharness.runtime.llm.ProviderModelCatalog;
+import com.pubbge.liharness.runtime.session.EventSourcedSessions;
+import com.pubbge.liharness.session.Sessions;
 import java.nio.file.Path;
+import java.time.Clock;
 import java.util.ArrayList;
 import java.util.List;
 import java.util.Objects;
 import java.util.Optional;
+import java.util.concurrent.ExecutorService;
+import java.util.concurrent.Executors;
+import java.util.concurrent.ThreadFactory;
+import java.util.concurrent.atomic.AtomicInteger;
 
 /**
  * 一个运行中的 LiHarness 实例：内核、内核服务和已安装的插件。
  *
- * <p>启动时先把内核服务（{@link Credentials}、{@link ModelCatalog}）注册到服务表，再按顺序安装插件。
- * 外层（如 HTTP 服务）只通过这个类访问内核。
+ * <p>启动时先把内核服务（{@link Credentials}、{@link Sessions}、{@link ModelCatalog}）注册到服务表，
+ * 再按顺序安装插件。外层（如 HTTP 服务）只通过这个类访问内核。
  */
 public final class Harness implements AutoCloseable {
 
@@ -34,7 +43,9 @@
     private final ExtensionRegistry extensions;
     private final ServiceRegistry services;
     private final PluginHost plugins;
+    private final Sessions sessions;
     private final ModelCatalog models;
+    private final TurnRunner turns;
 
     private Harness(Builder builder) {
         this.settings = new SettingsFile(builder.home.resolve("settings.yaml"));
@@ -42,11 +53,15 @@
         this.events = new EventBus();
         this.extensions = new ExtensionRegistry();
         this.services = new ServiceRegistry(events);
+        this.sessions = new EventSourcedSessions(services, events, Clock.systemUTC());
         this.models = new ProviderModelCatalog(extensions.extensions(ExtensionPoints.MODEL_PROVIDER), settings);
+        this.turns = new TurnRunner(sessions, extensions.extensions(ExtensionPoints.AGENT),
+            Executors.newCachedThreadPool(new TurnThreads()));
         this.plugins = new PluginHost(extensions, services, events, settings, credentials,
             builder.home.resolve("plugins"));
 
         services.provide(Credentials.class, credentials);
+        services.provide(Sessions.class, sessions);
         services.provide(ModelCatalog.class, models);
         builder.plugins.forEach(plugins::install);
     }
@@ -67,8 +82,16 @@
         return plugins;
     }
 
+    public Sessions sessions() {
+        return sessions;
+    }
+
     public ModelCatalog models() {
         return models;
+    }
+
+    public Extensions<Agent> agents() {
+        return extensions.extensions(ExtensionPoints.AGENT);
     }
 
     public <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point) {
@@ -80,14 +103,19 @@
         return services.find(type);
     }
 
-    /** 订阅插件状态等事件。 */
+    public TurnRunner turns() {
+        return turns;
+    }
+
+    /** 订阅会话记录、实时进度、插件状态等事件。 */
     public EventBus events() {
         return events;
     }
 
-    /** 按启动的逆序停用插件。 */
+    /** 取消进行中的回合，再按启动的逆序停用插件。 */
     @Override
     public void close() {
+        turns.close();
         plugins.close();
     }
 
@@ -116,4 +144,17 @@
             return new Harness(this);
         }
     }
+
+    /** 回合线程：守护线程，带编号便于在日志和线程转储中辨认。 */
+    private static final class TurnThreads implements ThreadFactory {
+
+        private final AtomicInteger counter = new AtomicInteger();
+
+        @Override
+        public Thread newThread(Runnable task) {
+            Thread thread = new Thread(task, "liharness-turn-" + counter.incrementAndGet());
+            thread.setDaemon(true);
+            return thread;
+        }
+    }
 }
```

`Sessions` 是内核服务。回合线程池（`TurnThreads`）从 server 挪到了这里。关闭时先停止所有回合，再停用插件——回合运行时会用到插件注册的东西。

### 7. `plugins`

#### `memorystore`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/memorystore/InMemorySessionStore.java
package com.pubbge.liharness.plugins.memorystore;

import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionInfo;
import com.pubbge.liharness.session.SessionStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 线程安全的内存实现。 */
final class InMemorySessionStore implements SessionStore {

    private final Map<String, SessionInfo> infos = new LinkedHashMap<>();
    private final Map<String, List<SessionEntry>> entries = new LinkedHashMap<>();

    @Override
    public synchronized void create(SessionInfo info) {
        infos.put(info.id(), info);
        entries.put(info.id(), new ArrayList<>());
    }

    @Override
    public synchronized void append(SessionEntry entry) {
        List<SessionEntry> list = entries.get(entry.sessionId());
        if (list == null) {
            throw new IllegalArgumentException("会话 " + entry.sessionId() + " 不存在");
        }
        list.add(entry);
    }

    @Override
    public synchronized List<SessionInfo> list() {
        return List.copyOf(infos.values());
    }

    @Override
    public synchronized List<SessionEntry> load(String sessionId) {
        return List.copyOf(entries.getOrDefault(sessionId, List.of()));
    }

    @Override
    public synchronized void delete(String sessionId) {
        infos.remove(sessionId);
        entries.remove(sessionId);
    }
}
```

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/memorystore/MemoryStorePlugin.java
package com.pubbge.liharness.plugins.memorystore;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.session.SessionStore;

/**
 * 提供内存中的 {@link SessionStore}，重启后会话丢失。用于测试，或不希望在磁盘上留下记录的场景；
 * 与 jsonl-store 同时启用时，后启动的那个生效。
 */
public final class MemoryStorePlugin implements Plugin {

    @Override
    public String id() {
        return "memory-store";
    }

    @Override
    public String description() {
        return "把会话保存在内存中，重启后丢失";
    }

    @Override
    public void apply(PluginContext context) {
        context.provide(SessionStore.class, new InMemorySessionStore());
    }
}
```

所有方法 `synchronized`，`load` 和 `list` 返回拷贝，调用方拿到的列表不会被并发修改。

#### `agentloop/AgentLoop`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatResponse;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.llm.Tokens;
import com.pubbge.liharness.session.ContextUsage;
import com.pubbge.liharness.session.LiveUpdate;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import java.util.List;

/**
 * 通用的对话 Agent：把会话日志投影成消息，调用当前模型，把回答追加进会话。
 *
 * <p>无状态：每次都从会话日志投影出消息，同一实例可以同时服务多个会话。调用模型前记录上下文构成。
 */
final class AgentLoop implements Agent {

    private final ModelCatalog models;

    AgentLoop(ModelCatalog models) {
        this.models = models;
    }

    @Override
    public String name() {
        return "default";
    }

    @Override
    public String description() {
        return "通用助手：对话";
    }

    @Override
    public void run(AgentRun run) {
        Session session = run.session();
        ResolvedModel model = models.resolve(models.defaultModel());
        run.cancel().throwIfCancelled();
        List<Message> messages = session.messages();
        ChatRequest request = new ChatRequest("", messages, model.info().maxOutputTokens());
        session.append(new SessionEvent.ModelCalled(1, model.id().toString(), measure("", messages)), name());
        ChatResponse response = model.model().stream(request, run.cancel()).collect(chunk -> forward(session, chunk));
        session.append(new SessionEvent.AssistantMessage(response.text(), response.reasoning(), List.of(),
            response.usage(), model.id().toString()), name());
        if (response.finishReason() == FinishReason.MAX_TOKENS) {
            run.endWith(TurnOutcome.MAX_TOKENS, "回答达到输出长度上限被截断了，可以回复“继续”让它接着写。");
        }
    }

    private static void forward(Session session, ChatChunk chunk) {
        if (chunk instanceof ChatChunk.TextDelta delta) {
            session.publish(new LiveUpdate.TextDelta(delta.text()));
        } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
            session.publish(new LiveUpdate.ReasoningDelta(delta.text()));
        }
    }

    /** 按来源拆分这次调用的上下文。 */
    static ContextUsage measure(String system, List<Message> messages) {
        int users = 0;
        int assistants = 0;
        long userTokens = 0;
        long assistantTokens = 0;
        for (Message message : messages) {
            switch (message.role()) {
                case USER -> {
                    users++;
                    userTokens += Tokens.estimate(message.text());
                }
                case ASSISTANT -> {
                    assistants++;
                    assistantTokens += Tokens.estimate(message.text());
                }
            }
        }
        return new ContextUsage(new ContextUsage.Part(system.isEmpty() ? 0 : 1, Tokens.estimate(system)),
            ContextUsage.Part.EMPTY, new ContextUsage.Part(users, userTokens),
            new ContextUsage.Part(assistants, assistantTokens), ContextUsage.Part.EMPTY);
    }
}
```

这就是[第 04 章](04-cancel-and-errors.md) `ChatController.run` 的逻辑，换了一个家：

- 历史从 `session.messages()` 来，而不是前端传进来。
- 实时片段通过 `session.publish` 推出去，而不是直接写 SSE。
- 回答写进会话，而不是发 `done` 事件。
- 取消、出错不用处理：异常直接往外抛，`TurnExecution` 会接住。

**它不知道 HTTP 的存在**，这是这次重构最重要的收获：同一个 Agent 可以被 HTTP 接口调用，也可以被测试直接调用，以后还可以被另一个 Agent 调用。

`measure` 按来源统计上下文，用 `Tokens.estimate` 估算 token 数。

#### `agentloop/AgentLoopPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopPlugin.java
package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.llm.ModelCatalog;
import java.util.Set;

/** 登记默认的对话 Agent {@code default}。 */
public final class AgentLoopPlugin implements Plugin {

    @Override
    public String id() {
        return "agent-loop";
    }

    @Override
    public String description() {
        return "调用模型回答用户的 Agent";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ModelCatalog.class);
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.AGENT, new AgentLoop(context.service(ModelCatalog.class)));
    }
}
```

#### `BuiltinPlugins`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
package com.pubbge.liharness.plugins;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.plugins.agentloop.AgentLoopPlugin;
import com.pubbge.liharness.plugins.memorystore.MemoryStorePlugin;
import com.pubbge.liharness.plugins.mock.MockPlugin;
import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
import java.util.List;

/** 随应用发布的插件。顺序只决定安装顺序，启动顺序由 {@link Plugin#requires()} 决定。 */
public final class BuiltinPlugins {

    private BuiltinPlugins() {
    }

    public static List<Plugin> all() {
        return List.of(
            new MemoryStorePlugin(),
            new MockPlugin(),
            new OpenAiPlugin(),
            new AgentLoopPlugin());
    }
}
```

### 8. `server`

删除 `ChatController`。`HarnessConfiguration` 去掉回合线程池：

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/HarnessConfiguration.java
package com.pubbge.liharness.server;

import com.pubbge.liharness.plugins.BuiltinPlugins;
import com.pubbge.liharness.runtime.Harness;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 启动内核并安装内置插件。内核是普通 Java 对象，Spring 只负责创建它、在退出时关闭它。 */
@Configuration(proxyBeanMethods = false)
class HarnessConfiguration {

    @Bean(destroyMethod = "close")
    Harness harness(ServerProperties properties) {
        return Harness.builder()
            .home(properties.dataDir())
            .plugins(BuiltinPlugins.all())
            .start();
    }

    /** SSE 心跳与父进程检查共用的定时线程。 */
    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService scheduler() {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "liharness-scheduler");
            thread.setDaemon(true);
            return thread;
        });
    }
}
```

`application.yaml` 的 `spring:` 下加上：

```yaml
  mvc:
    async:
      request-timeout: -1       # SSE 连接不设超时，由心跳检测断开
```

#### `SessionController`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/SessionController.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.SessionSummary;
import java.time.Instant;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 会话接口。前端打开一个会话时订阅 {@code /events}：先收到全部历史记录，之后是新记录和实时进度。
 */
@RestController
@RequestMapping("/api/sessions")
class SessionController {

    private final Harness harness;
    private final SessionEventStreams streams;

    SessionController(Harness harness, SessionEventStreams streams) {
        this.harness = harness;
        this.streams = streams;
    }

    @GetMapping
    List<SessionView> list() {
        return harness.sessions().list().stream().map(this::view).toList();
    }

    @PostMapping
    SessionView create() {
        Session session = harness.sessions().create();
        return new SessionView(session.info().id(), "新对话", session.info().createdAt(), session.info().createdAt(), false);
    }

    /** 删除全部会话；正在回答的会话保留。 */
    @DeleteMapping
    ResponseEntity<Void> deleteAll() {
        for (SessionSummary summary : harness.sessions().list()) {
            if (harness.turns().activeIn(summary.id()).isEmpty()) {
                harness.sessions().delete(summary.id());
            }
        }
        return ResponseEntity.noContent().build();
    }

    /** 正在回答的会话不能删除，返回 409。 */
    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable String id) {
        if (harness.turns().activeIn(id).isPresent()) {
            throw new IllegalStateException("这个会话正在回答，请先停止");
        }
        harness.sessions().delete(id);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/{id}")
    SessionView rename(@PathVariable String id, @RequestBody Rename request) {
        String title = request.title() == null ? "" : request.title().strip();
        if (title.isEmpty()) {
            throw new IllegalArgumentException("标题不能为空");
        }
        session(id).append(new SessionEvent.Renamed(title), null);
        return harness.sessions().list().stream().filter(s -> s.id().equals(id)).findFirst().map(this::view).orElseThrow();
    }

    /** 清空对话：之前的内容不再发给模型，也不再显示；记忆、待办和审批信任一并清空。 */
    @PostMapping("/{id}/clear")
    ResponseEntity<Void> clear(@PathVariable String id) {
        if (harness.turns().activeIn(id).isPresent()) {
            throw new IllegalStateException("这个会话正在回答，请先停止");
        }
        session(id).append(new SessionEvent.HistoryCleared(), null);
        return ResponseEntity.noContent().build();
    }

    /**
     * SSE：{@code entry} 是会话记录，{@code live} 是实时进度。
     *
     * @param after 只推送序号大于它的记录，断线重连时传最后收到的序号
     */
    @GetMapping("/{id}/events")
    SseEmitter events(@PathVariable String id, @RequestParam(defaultValue = "0") long after) {
        return streams.open(id, after);
    }

    private Session session(String id) {
        return harness.sessions().find(id).orElseThrow(() -> new IllegalArgumentException("没有 id 为 " + id + " 的会话"));
    }

    private SessionView view(SessionSummary summary) {
        return new SessionView(summary.id(), summary.title(), summary.createdAt(), summary.updatedAt(),
            harness.turns().activeIn(summary.id()).isPresent());
    }

    record SessionView(String id, String title, Instant createdAt, Instant updatedAt, boolean running) {
    }

    record Rename(String title) {
    }
}
```

重命名、清空都只是往日志里追加一条事件。正在回答的会话不能删除、不能清空。

#### `TurnController`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/TurnController.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.agent.RunningTurn;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 发起和停止回合。回合的过程通过会话的事件流推送，这里只返回回合 id。 */
@RestController
class TurnController {

    static final String DEFAULT_AGENT = "default";

    private final Harness harness;

    TurnController(Harness harness) {
        this.harness = harness;
    }

    /**
     * @return 202 和回合 id；输入为空返回 400，会话已有进行中的回合返回 409，Agent 缺少依赖返回 422
     */
    @PostMapping("/api/sessions/{sessionId}/turns")
    ResponseEntity<TurnStarted> start(@PathVariable String sessionId, @RequestBody StartTurn request) {
        if (request.input() == null || request.input().isBlank()) {
            throw new BadRequestException("请输入内容");
        }
        String agent = request.agent() == null || request.agent().isBlank() ? DEFAULT_AGENT : request.agent();
        RunningTurn turn = harness.turns().start(sessionId, agent, request.input().strip());
        return ResponseEntity.accepted().body(new TurnStarted(turn.turnId()));
    }

    /** 回合不存在或已结束时返回 404。 */
    @DeleteMapping("/api/turns/{turnId}")
    ResponseEntity<Void> cancel(@PathVariable String turnId) {
        return harness.turns().cancel(turnId) ? ResponseEntity.accepted().build() : ResponseEntity.notFound().build();
    }

    record StartTurn(String agent, String input) {
    }

    record TurnStarted(String turnId) {
    }
}
```

#### `EntryView`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/EntryView.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.session.LiveEntry;
import com.pubbge.liharness.session.SessionEntry;
import java.time.Instant;

/**
 * 会话记录的 JSON 形式。{@code type} 是事件的类型名（如 UserMessage），前端据此解释 {@code event} 的字段。
 */
record EntryView(String sessionId, long sequence, Instant at, String agent, String type, Object event) {

    static EntryView of(SessionEntry entry) {
        return new EntryView(entry.sessionId(), entry.sequence(), entry.at(), entry.agent(),
            entry.event().getClass().getSimpleName(), entry.event());
    }

    /** 实时进度的 JSON 形式，没有序号。 */
    record Live(String sessionId, String type, Object update) {

        static Live of(LiveEntry entry) {
            return new Live(entry.sessionId(), entry.update().getClass().getSimpleName(), entry.update());
        }
    }
}
```

事件推给前端时带上 `type`（record 的类名），前端据此知道 `event` 里有哪些字段。这比给每个 record 加 Jackson 的多态注解（`@JsonTypeInfo`）更简单，而且 api 模块不需要依赖 Jackson。

#### `SessionEventStreams`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/SessionEventStreams.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.kernel.Registration;
import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.session.LiveEntry;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import java.io.IOException;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 把某个会话的新记录（{@code entry}）和实时进度（{@code live}）推给 SSE 连接。
 *
 * <p>事件监听器运行在追加记录的线程上，并且持有会话的锁，所以它只把事件放进队列；所有发送都在调度线程上
 * 串行执行，不会与会话的锁互相等待。连接建立时先订阅，再在调度线程上补发序号大于 after 的历史记录，
 * 补发完成之前队列只积累不发送；按序号去重，保证不丢不重。每 15 秒发送一次注释行作为心跳。
 */
@Component
class SessionEventStreams {

    private static final long HEARTBEAT_SECONDS = 15;

    private final Harness harness;
    private final ScheduledExecutorService scheduler;

    SessionEventStreams(Harness harness, ScheduledExecutorService scheduler) {
        this.harness = harness;
        this.scheduler = scheduler;
    }

    /**
     * @throws IllegalArgumentException 会话不存在
     */
    SseEmitter open(String sessionId, long afterSequence) {
        Session session = harness.sessions().find(sessionId)
            .orElseThrow(() -> new IllegalArgumentException("没有 id 为 " + sessionId + " 的会话"));
        Stream stream = new Stream(afterSequence);
        stream.entries = harness.events().subscribe(SessionEntry.class, entry -> {
            if (entry.sessionId().equals(sessionId)) {
                stream.enqueue(entry);
            }
        });
        stream.live = harness.events().subscribe(LiveEntry.class, entry -> {
            if (entry.sessionId().equals(sessionId)) {
                stream.enqueue(entry);
            }
        });
        stream.emitter.onCompletion(stream::close);
        stream.emitter.onTimeout(stream::close);
        stream.emitter.onError(error -> stream.close());
        scheduler.execute(() -> stream.start(session.entries()));
        stream.heartbeat = scheduler.scheduleWithFixedDelay(stream::heartbeat, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS,
            TimeUnit.SECONDS);
        return stream.emitter;
    }

    /** 一条 SSE 连接。除 enqueue 外的方法都只在调度线程上调用。 */
    private final class Stream {

        final SseEmitter emitter = new SseEmitter(0L);
        final Queue<Object> queue = new ConcurrentLinkedQueue<>();
        Registration entries;
        Registration live;
        ScheduledFuture<?> heartbeat;
        private long lastSequence;
        private volatile boolean ready;
        private volatile boolean closed;

        Stream(long afterSequence) {
            this.lastSequence = afterSequence;
        }

        /** 任意线程调用：只入队，发送交给调度线程。 */
        void enqueue(Object event) {
            queue.add(event);
            if (ready) {
                scheduler.execute(this::drain);
            }
        }

        void start(Iterable<SessionEntry> backlog) {
            backlog.forEach(this::sendEntry);
            ready = true;
            drain();
        }

        void drain() {
            Object event;
            while (!closed && (event = queue.poll()) != null) {
                if (event instanceof SessionEntry entry) {
                    sendEntry(entry);
                } else if (event instanceof LiveEntry entry) {
                    send("live", EntryView.Live.of(entry));
                }
            }
        }

        void heartbeat() {
            if (closed) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException e) {
                close();
            }
        }

        private void sendEntry(SessionEntry entry) {
            if (entry.sequence() > lastSequence) {
                lastSequence = entry.sequence();
                send("entry", EntryView.of(entry));
            }
        }

        private void send(String name, Object data) {
            if (closed) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                close();
            }
        }

        synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (entries != null) {
                entries.close();
            }
            if (live != null) {
                live.close();
            }
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
            queue.clear();
            try {
                emitter.complete();
            } catch (IllegalStateException e) {
                // 连接已经结束
            }
        }
    }
}
```

对照上面"不丢不重"的设计看：

- `open`：先订阅两种事件（只入队），然后在调度线程上执行 `start`。
- `start`：发送历史中序号大于 `after` 的记录，然后把 `ready` 置为 true 并清空队列。
- `enqueue`：只有 `ready` 之后才触发发送，之前只积累。
- `sendEntry`：按 `lastSequence` 去重。
- `close`：取消订阅、取消心跳、结束响应，可以被重复调用。

`ready` 和 `closed` 是 `volatile`：它们在回合线程（`enqueue`）里读，在调度线程里写。

#### `ControlController`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ControlController.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.kernel.PluginStatus;
import java.lang.System.Logger.Level;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 观测面板与插件开关。 */
@RestController
class ControlController {

    private static final System.Logger LOG = System.getLogger(ControlController.class.getName());

    private final Harness harness;

    ControlController(Harness harness) {
        this.harness = harness;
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

    /**
     * @param panels        各个观测面板的数据
     * @param runningTurnId 会话中正在进行的回合，没有时为 null
     */
    record State(Map<String, Object> panels, String runningTurnId) {
    }

    record Switch(boolean enabled) {
    }
}
```

`GET /api/state` 汇总所有 `Inspector` 的数据，现在返回空的 `panels`。单个面板出错时这一块为 null，不影响其他面板。

#### `ApiExceptionHandler`

加上 `IllegalStateException` → 409：

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ApiExceptionHandler.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 把内核抛出的异常映射成 HTTP 状态码，响应体为 {@code {"message": "..."}}，前端原样展示。 */
@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler(BadRequestException.class)
    ResponseEntity<Map<String, String>> badRequest(BadRequestException e) {
        return body(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** 引用的会话、回合、Agent、插件不存在。 */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> notFound(IllegalArgumentException e) {
        return body(HttpStatus.NOT_FOUND, e.getMessage());
    }

    /** 状态冲突，例如会话已有进行中的回合。 */
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> conflict(IllegalStateException e) {
        return body(HttpStatus.CONFLICT, e.getMessage());
    }

    /** 配置缺失或错误，例如模型没有 API Key。 */
    @ExceptionHandler(ConfigurationException.class)
    ResponseEntity<Map<String, String>> configuration(ConfigurationException e) {
        return body(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
    }

    /** 测试连接等直接调用模型的接口失败。 */
    @ExceptionHandler(ChatException.class)
    ResponseEntity<Map<String, String>> model(ChatException e) {
        return body(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    private static ResponseEntity<Map<String, String>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message == null ? status.getReasonPhrase() : message));
    }
}
```

## 前端改动

从这一章开始，前端换成**完整版**：把参考答案（`dev-testing-1203` 分支）的 `desktop/src/` 整个取出来，覆盖现有的文件：

```bash
git checkout dev-testing-1203 -- desktop/src
```

之后的章节都不再改前端——后端每增加一项能力，界面上对应的部分就会"亮起来"。

主要的新文件：

| 文件 | 作用 |
|---|---|
| `state/sessions.ts` | 会话的全局状态（zustand）：会话列表、当前会话、订阅、发起和停止回合 |
| `state/transcript.ts` | 纯函数：把事件和实时进度变成界面上的对话（`applyEntry`、`applyLive`） |
| `state/trace.ts` | 纯函数：把事件变成执行时序图 |
| `components/Sidebar.tsx` | 左侧会话列表 |
| `components/ToolCard.tsx` | 工具调用卡片（下一章开始出现） |
| `observe/Observe.tsx`、`SequenceDiagram.tsx` | 右侧观测面板和时序图 |

可以重点读一下 `state/transcript.ts`：前端也是"事件溯源"的，界面上的对话完全由事件推导出来，和后端的 `MessageProjection` 是同一个思路的两种投影。`sessions.ts` 里的 `watch` 函数实现了断线自动重连：从最后收到的序号继续订阅。

## 验证

### curl

```bash
./mvnw -q package -DskipTests
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev
```

```bash
H="Authorization: Bearer dev-token"
# 新建会话
curl -s -X POST http://127.0.0.1:8765/api/sessions -H "$H"
# {"id":"<会话 id>","title":"新对话",...}

# 终端 A：订阅
curl -N "http://127.0.0.1:8765/api/sessions/<会话 id>/events?after=0" -H "$H"

# 终端 B：提问
curl -s -X POST http://127.0.0.1:8765/api/sessions/<会话 id>/turns \
  -H "$H" -H "Content-Type: application/json" -d '{"input":"你好"}'
```

终端 A 依次出现 `TurnStarted`、`UserMessage`、`ModelCalled`、一串 `live`、`AssistantMessage`、`TurnFinished`。

关掉终端 A，用 `after=2` 重新订阅，只会收到序号 3 以后的事件。

### 桌面应用

1. 发一句话，左侧出现会话，标题是这句话的开头。
2. 回答过程中点左上角新建会话、再切回来，输出接着显示。
3. 按 Ctrl+R（macOS 上 Cmd+R）刷新页面，对话还在。
4. 打开右侧观测面板的时序图，能看到"用户 → Agent → 模型 → Agent"的完整过程。
5. 点顶栏的清空按钮，对话消失；再提问，模型不记得之前的内容。
6. 同一个会话回答中再发一句，提示"这个会话正在回答上一个问题"。

## 常见问题

**刷新后对话消失，或者重复出现。** 检查 `SessionEventStreams` 是否先订阅再发历史，并按序号去重。

**回答显示完整，但下一轮模型不记得上一轮。** 检查 `MessageProjection` 是否处理了 `AssistantMessage`。

**重启后会话没了。** 正常：本章用的是内存存储，[第 09 章](09-jsonl-store.md)换成磁盘。

## 小结

会话变成了一份只追加的事件日志，前端、模型、存储从同一份日志各取所需；回合由 Agent 驱动，在后端独立运行，前端只是订阅者。

Agent 现在只会"调一次模型"。→ [第 08 章](08-tools.md)：让它学会调用工具。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[06 配置文件与设置页](06-settings.md) · 下一章：[08 工具与 Agent Loop](08-tools.md)
<!-- nav:end -->
