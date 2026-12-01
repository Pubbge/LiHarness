# LiHarness 开发者指南

> 面向第一次接触本项目的开发者：读完应当能回答三个问题——**它由哪些部分组成**、**一次对话在内部是怎么跑完的**、**我要加一个能力该改哪里**。
>
> 本文对应 `rewrite/plugin-architecture` 分支的代码（四模块：api / runtime / plugins / server）。`docs/architecture.md`、`docs/plugin-architecture.md` 和 README 中的部分描述（如 `liharness-core`、`liharness-app`、"第一阶段没有插件系统"）写于重写之前，以本文和代码为准。

---

## 目录

1. [一句话概括](#1-一句话概括)
2. [仓库结构与模块依赖](#2-仓库结构与模块依赖)
3. [三个核心设计决定](#3-三个核心设计决定)
4. [内核：插件、服务、扩展点](#4-内核插件服务扩展点)
5. [一个回合是怎么跑完的](#5-一个回合是怎么跑完的)
6. [会话事件模型](#6-会话事件模型)
7. [工具管线、拦截器与审批](#7-工具管线拦截器与审批)
8. [模型层](#8-模型层)
9. [系统提示词的组装](#9-系统提示词的组装)
10. [内置插件一览](#10-内置插件一览)
11. [桌面外壳与前后端通信](#11-桌面外壳与前后端通信)
12. [配置与数据目录](#12-配置与数据目录)
13. [扩展指南（按场景）](#13-扩展指南按场景)
14. [编码约定与常见坑](#14-编码约定与常见坑)
15. [构建、运行与测试](#15-构建运行与测试)
16. [当前限制](#16-当前限制)

---

## 1. 一句话概括

LiHarness 是一个桌面 AI Agent 运行框架：**Tauri 窗口负责界面和进程生命周期，Java 后端负责全部智能体逻辑；后端是一个很小的内核，几乎所有能力（模型接入、工具、护栏、会话存储、Agent 本身）都以插件形式挂上去。**

```mermaid
flowchart LR
    subgraph Desktop["desktop（Tauri 2）"]
        UI["React 19 前端<br/>对话 / 观测面板 / 设置"]
        Shell["Rust 进程管家<br/>backend.rs"]
    end
    subgraph Backend["Java 后端进程"]
        Server["liharness-server<br/>Spring Boot：REST + SSE"]
        Runtime["liharness-runtime<br/>内核：Harness / PluginHost / TurnRunner"]
        Plugins["liharness-plugins<br/>内置插件"]
        API["liharness-api<br/>接口与数据类型"]
    end
    Shell -- "启动 java -jar，传端口/令牌/父 PID" --> Server
    UI -- "HTTP + Bearer 令牌<br/>SSE 订阅会话事件" --> Server
    Server --> Runtime
    Runtime --> API
    Plugins --> API
    Server -. "启动时安装" .-> Plugins
```

---

## 2. 仓库结构与模块依赖

```
LiHarness/
├── pom.xml                         # Maven 父工程：JDK 17，Spring Boot 3.4.1
├── backend/
│   ├── liharness-api/              # 插件 SDK：只有接口、record、sealed 类型，不依赖 Spring
│   ├── liharness-runtime/          # 内核实现：插件宿主、事件总线、会话、工具管线、回合调度
│   ├── liharness-plugins/          # 随应用发布的内置插件
│   └── liharness-server/           # Spring Boot 应用：HTTP 接口、SSE、令牌校验、父进程看门狗
├── desktop/
│   ├── src-tauri/                  # Rust：拉起/回收 Java 进程，把连接信息交给前端
│   └── src/                        # React + TypeScript 前端
└── docs/                           # 架构文档、ADR、教程
```

依赖方向是单向的，**越往下越稳定**：

```mermaid
flowchart TB
    server[liharness-server] --> runtime[liharness-runtime]
    server --> plugins[liharness-plugins]
    plugins --> api[liharness-api]
    runtime --> api
```

| 模块 | 放什么 | 不放什么 |
|---|---|---|
| `liharness-api` | 插件能看到的一切：`Plugin`、`PluginContext`、扩展点、`Tool`、`Agent`、`ModelProvider`、`SessionEvent`…… | 任何实现、任何框架依赖 |
| `liharness-runtime` | 内核实现：`Harness`、`PluginHost`、`ServiceRegistry`、`ExtensionRegistry`、`EventBus`、`TurnRunner`、`ToolPipeline`、`EventSourcedSessions`、配置文件读写 | 具体工具、具体模型、HTTP |
| `liharness-plugins` | 具体能力：OpenAI 兼容模型、文件/命令/网页工具、护栏、技能、MCP、压缩、AgentLoop…… | 对 runtime 的依赖（插件只依赖 api） |
| `liharness-server` | 把 `Harness` 暴露成 HTTP：控制器、SSE 推送、令牌过滤器、看门狗 | 业务逻辑 |

**关键约束：插件只依赖 `liharness-api`。** 插件需要内核的什么，都通过 `PluginContext` 拿，不 import runtime 里的类。这保证了将来外部插件 jar 只需要 api 一个依赖。

Java 包名统一以 `com.pubbge.liharness` 开头，按功能分包（`llm`、`tool`、`session`、`agent`……），而不是按 controller/service/dao 分层。

---

## 3. 三个核心设计决定

### 3.1 微内核 + 插件：内核只做"连接"

内核本身**不包含任何具体能力**。它只提供：

- 一个**服务表**（每种类型一个当前生效的实现，比如 `SessionStore`）；
- 一组**扩展点**（每种类型可以同时有多个实现，比如 `Tool`）；
- 一个**事件总线**；
- 插件的**生命周期管理**；
- 少数几个必须由内核统一实现的服务：`Sessions`、`ToolInvoker`、`ModelCatalog`、`SystemPromptAssembler`、`Credentials`。

连"会话存在磁盘上"（`jsonl-store`）、"能调用 DeepSeek"（`openai`）、"会循环调用工具的 Agent"（`agent-loop`）都是插件。停用任意一个插件，它注册的东西全部撤销，其他插件按依赖关系自动跟着启停。

### 3.2 会话 = 只追加的事件日志

会话没有"当前状态"字段。它只有一个**只追加、不修改**的事件列表（`SessionEvent`），其他一切都由这个列表推导：

```mermaid
flowchart LR
    Log["会话事件日志<br/>TurnStarted / UserMessage / AssistantMessage /<br/>ToolCallFinished / Compacted / ..."]
    Log -- "MessageProjection" --> Msgs["发给模型的消息"]
    Log -- "SSE entry 事件" --> UI["前端对话与时序图"]
    Log -- "SessionStore" --> Disk["JSONL 文件"]
    Log -- "ToolCalls.succeeded() 重放" --> State["记忆 / 待办 等工具状态"]
```

好处：

- **一处写，多处读**：模型看到什么、界面显示什么、磁盘存什么，永远一致；
- **断线续传简单**：前端带上最后收到的序号重连即可；
- **崩溃容忍**：回合中途被杀，投影时会给没有结果的工具调用补一条"未执行"，下次仍能正常调用模型；
- **插件状态不用另存**：记忆、待办这类状态直接从工具调用历史重放，清空对话时自然一起清空。

### 3.3 Agent 是扩展点

"Agent"不是内核写死的一个循环，而是 `ExtensionPoints.AGENT` 上的一个扩展：

- **大多数 Agent 用一份 md 角色文件定义**（名字、说明、可用工具、模型、最大步数 + 角色提示词），由 `agent-loop` 插件里的 `AgentLoop`（"调模型 → 执行工具 → 再调模型"）驱动；
- **需要自定义驱动或编排时写 Java**：实现 `Agent` 接口，或用 `Agents.sequence / parallel / loop` 组合已有 Agent；
- Agent 之间可以**委派**（`AgentRun.delegate`），每次委派开一个**子会话**，中间过程留在子会话里，只把结论交回来。

Agent 之间的依赖是**软依赖**：通过 `dependsOn()` 声明，只用于运行前检查和界面提示，不影响插件启停。

---

## 4. 内核：插件、服务、扩展点

### 4.1 插件接口

```java
public interface Plugin {
    String id();                                   // 全局唯一，也是 settings.yaml 中 plugins.<id> 的键
    default String description() { return ""; }
    default Set<Class<?>> requires() { return Set.of(); }  // 依赖的服务类型
    void apply(PluginContext context) throws Exception;    // 在这里完成全部注册
}
```

`apply` 里能做的事全部通过 `PluginContext`：

| 方法 | 作用 |
|---|---|
| `service(Class<T>)` | 取一个在 `requires()` 里声明过的服务；没声明会抛异常 |
| `provide(Class<T>, T)` | 提供一个单例服务（后提供的生效，撤销后回退到之前的） |
| `register(ExtensionPoint<T>, T)` | 往扩展点追加一项（同一扩展点内名字不能重复） |
| `extensions(ExtensionPoint<T>)` | 读取扩展点的**实时视图**，可以看到其他插件注册的扩展 |
| `on(Class<E>, listener)` | 订阅事件（监听器在发布者线程上执行，异常被隔离） |
| `onDispose(Runnable)` | 插件停用时的清理，比如关线程池、杀子进程 |
| `config()` | 本插件的配置节 `plugins.<id>` |
| `dataDirectory()` | 本插件专属数据目录 `~/.liharness/plugins/<id>/` |

**所有注册都记在插件作用域（`PluginScope`）里，停用时按注册逆序自动撤销。** 插件一般不需要自己写反注册逻辑。

### 4.2 服务 vs 扩展点

这是整个设计里最需要先分清的两个概念：

| | 服务（Service） | 扩展点（Extension Point） |
|---|---|---|
| 数量 | 同一类型**一个**生效 | 同一类型**多个**同时生效 |
| 注册 | `context.provide(Type.class, impl)` | `context.register(POINT, ext)` |
| 获取 | `requires()` 声明后 `context.service(Type.class)` | `context.extensions(POINT).all() / find(name)` |
| 参与依赖计算 | 是：`requires()` 里的服务全部可用时插件才启动 | 否：扩展点可以为空，读的时候是实时视图 |
| 例子 | `SessionStore`、`ToolApprovals`、`Sessions`、`ModelCatalog` | `Tool`、`ModelProvider`、`Agent`、`PromptSection` |

经验法则：**"必须有、且只能有一个"的用服务，"可以有零到多个"的用扩展点。**

内核定义的扩展点（`ExtensionPoints`）：

| 常量 | 类型 | 用途 |
|---|---|---|
| `MODEL_PROVIDER` | `ModelProvider` | 模型服务商，名字即 `ModelId` 的服务商部分 |
| `TOOL` | `Tool` | 给模型调用的工具 |
| `TOOL_INTERCEPTOR` | `ToolInterceptor` | 工具调用的横切逻辑，按 `order()` 串成链 |
| `PROMPT_SECTION` | `PromptSection` | 系统提示词段落，按 `order()` 拼接 |
| `CONTENT_GUARD` | `ContentGuard` | 用户输入 / 最终回答的确定性检查 |
| `INSPECTOR` | `Inspector` | 观测面板的一块数据 |
| `AGENT` | `Agent` | 可选用、可被委派的 Agent |

内核启动时自己提供的服务（`Harness` 构造函数里）：`Credentials`、`Sessions`、`ModelCatalog`、`ToolInvoker`、`SystemPromptAssembler`。插件提供的服务：`SessionStore`（`jsonl-store` / `memory-store`）、`ToolApprovals`（`guardrails`）。

### 4.3 插件生命周期

```mermaid
stateDiagram-v2
    [*] --> WAITING: install（未被停用）
    [*] --> DISABLED: install（settings 中已停用）
    WAITING --> ACTIVE: requires() 的服务全部可用，apply 成功
    WAITING --> FAILED: apply 抛异常（已注册的全部回滚）
    ACTIVE --> WAITING: 依赖的服务消失 / 配置变化需要重新应用
    ACTIVE --> DISABLED: 用户停用
    FAILED --> WAITING: 用户重新启用 / 配置变化
    DISABLED --> WAITING: 用户启用
```

`PluginHost` 的核心是 `reconcile()`：每当服务出现或消失（插件 `provide` 一个服务、插件被停用），它就循环检查，直到状态不再变化：

1. 先按启动逆序，把**依赖已经不满足**的 ACTIVE 插件停掉；
2. 再把**依赖已经满足**的 WAITING 插件启动。

因此 `BuiltinPlugins.all()` 里的顺序**只决定安装顺序**，真正的启动顺序由 `requires()` 决定。例如 `shell` 依赖 `ToolApprovals`，即使它排在 `guardrails` 之前安装，也会等 `guardrails` 提供了审批服务才启动；`guardrails` 被停用时，`shell` 会先被停掉——**不会出现"命令工具还在、审批没了"的状态**。

停用一个插件时，只有当某个依赖**仅**由它提供（`providerCount <= 1`）才连带停用依赖方。比如同时启用 `jsonl-store` 和 `memory-store`，停掉其中一个不会影响依赖 `Sessions` 的插件。

配置热更新：`PluginHost.reloadSettings()` 会比较每个插件当前配置与上次应用时的配置，有变化就"停用 → 重新应用"。所以**插件只需要在 `apply` 里读配置**，不用自己监听文件。

### 4.4 事件总线

`EventBus` 是进程内的同步发布订阅，按事件的 Java 类型分发。主要事件：

| 事件类型 | 何时发布 | 典型订阅者 |
|---|---|---|
| `SessionEntry` | 会话追加了一条事件（已持久化） | SSE 推送、`skills`（命中触发词）、`compaction`（回合结束后检查）、`guardrails`（清空对话时撤销信任） |
| `LiveEntry` | 回合中的实时进度（文本增量、工具开始、工具进度），不持久化 | SSE 推送 |
| `PluginStateChanged` | 插件状态变化 | 界面 |
| `ServiceRegistry.ServiceChanged` | 服务表变化 | `PluginHost.reconcile()` |

注意：**监听器在发布者线程上执行**。`SessionEntry` 是在 `Session.append` 持锁时发布的，监听器里不要做耗时操作；需要调模型之类的重活，像 `compaction` 一样丢到自己的线程池里。

---

## 5. 一个回合是怎么跑完的

以用户在界面上问"现在几点了？"为例：

```mermaid
sequenceDiagram
    autonumber
    participant UI as 前端
    participant TC as TurnController
    participant TR as TurnRunner
    participant TE as TurnExecution
    participant AL as AgentLoop（default）
    participant MC as ModelCatalog / ChatModel
    participant TP as ToolPipeline
    participant S as Session（事件日志）

    UI->>TC: POST /api/sessions/{id}/turns {input, agent}
    TC->>TR: start(sessionId, "default", input)
    TR-->>UI: 202 {turnId}（之后的进展全部走 SSE）
    TR->>TE: 在回合线程池上 execute(...)
    TE->>S: append TurnStarted, UserMessage
    TE->>TE: ContentGuard.checkInput（命中 → GuardBlocked，结局 BLOCKED）
    TE->>AL: agent.run(AgentRun)
    loop 每一步，最多 maxSteps 次
        AL->>AL: SystemPromptAssembler 组装系统提示词
        AL->>S: messages()（由日志投影出模型消息）
        AL->>S: append ModelCalled（记录上下文构成）
        AL->>MC: stream(ChatRequest, cancel)
        MC-->>S: publish LiveUpdate.TextDelta / ReasoningDelta（逐字推给前端）
        AL->>S: append AssistantMessage（含 toolCalls）
        alt 没有工具调用
            AL-->>TE: 返回（必要时 endWith MAX_TOKENS）
        else 有工具调用
            AL->>S: publish ToolCallStarted
            AL->>TP: invoke(call, profile.tools(), ctx)
            TP->>TP: 拦截器链 → Tool.invoke
            AL->>S: append ToolCallFinished
        end
    end
    TE->>S: append TurnFinished(outcome, usage)
```

要点：

- **HTTP 请求立即返回**，回合在 `liharness-turn-N` 守护线程上异步执行。前端通过 `GET /api/sessions/{id}/events` 的 SSE 连接看到全部进展。
- **同一会话同一时刻只允许一个回合**（`TurnRunner.bySession`），重复提交返回 409。
- **启动前检查 Agent 的 `dependsOn()`**，缺少依赖的 Agent 直接报错（422），不会跑到一半才失败。
- **`TurnExecution` 不抛异常**：Agent 抛出的 `CancelledException` 变成 `CANCELLED`，其他异常变成 `FAILED`，并且**每个 `TurnStarted` 都恰好对应一个 `TurnFinished`**。
- **`AgentLoop` 是无状态的**：每一步都重新从会话日志投影消息，同一个实例同时服务所有会话。
- **取消**：`DELETE /api/turns/{turnId}` → `CancellationToken.cancel()`。模型流的 `next()`、工具里的 `throwIfCancelled()`、审批等待都会响应取消。委派时子回合拿到的是 `cancel.child()`，父取消会传给子。

### 回合结局 `TurnOutcome`

| 值 | 含义 |
|---|---|
| `COMPLETED` | 正常结束 |
| `CANCELLED` | 用户点了停止 |
| `FAILED` | 异常（模型调用失败、配置错误等），`error` 字段说明原因 |
| `BLOCKED` | 输入被 `ContentGuard` 拦下，没有调用模型 |
| `MAX_STEPS` | 达到角色的最大步数 |
| `MAX_TOKENS` | 模型输出被截断 |

### 委派（子 Agent）

```mermaid
flowchart LR
    Parent["父会话<br/>DelegationStarted → DelegationFinished"]
    Child["子会话（parentId = 父会话）<br/>TurnStarted / UserMessage / ... / TurnFinished"]
    Parent -- "AgentRun.delegate(agent, input)" --> Child
    Child -- "AgentResult(sessionId, outcome, text, error)" --> Parent
```

- 子回合在**当前线程同步执行**，同样走 `TurnExecution`，所以子会话的日志结构和顶层会话完全一样；
- 子回合**不做输入守卫**（输入来自模型而不是用户）；
- `parallel(...)` 把多个委派放到回合线程池上并发执行，按传入顺序返回；
- 带类型的 `delegate(agent, input, Class<T>)` 会要求对方只输出 JSON，解析失败自动重试一次；
- 会话列表只显示顶层会话，删除会话会连同子会话一起删除。

---

## 6. 会话事件模型

### 6.1 持久化事件 `SessionEvent`（sealed interface）

| 事件 | 写入者 | 投影成模型消息？ |
|---|---|---|
| `TurnStarted(turnId, agent)` | `TurnExecution` | 否 |
| `UserMessage(text)` | `TurnExecution` | 是：user 消息 |
| `SkillActivated(name, characters)` | `skills` 插件 | 否（影响系统提示词） |
| `ModelCalled(step, model, context)` | `AgentLoop` | 否（观测用：上下文构成） |
| `AssistantMessage(text, reasoning, toolCalls, usage, model)` | `AgentLoop` / `AgentRun.reply` | 是：assistant 消息（空文本且无工具调用时跳过；reasoning 不发回模型） |
| `GuardBlocked(stage, subject, reason)` | 守卫、`ToolGuard` | 否 |
| `ApprovalRequested(...)` / `ApprovalResolved(...)` | `guardrails` 的 `ApprovalDesk` | 否 |
| `ToolCallFinished(callId, toolName, result, duration)` | `AgentLoop` | 是：tool 消息（找不到对应调用的结果被丢弃） |
| `DelegationStarted` / `DelegationFinished` | `SessionAgentRun` | 否 |
| `TurnFinished(turnId, outcome, error, usage)` | `TurnExecution` | 否 |
| `Compacted(summary, keepFromSequence, ...)` | `compaction` 插件 | 是：以 `[对话摘要]` 开头的 user 消息，代替序号更早的内容 |
| `HistoryCleared()` | 清空对话接口 | 之前的内容全部不再投影 |
| `Renamed(title)` | 重命名接口 | 否 |

每条事件包在 `SessionEntry(sessionId, sequence, at, agent, event)` 里，`sequence` 在会话内从 1 连续递增。

投影规则集中在 `runtime/session/MessageProjection.java`：

1. 只看最后一次 `HistoryCleared` 之后的内容；
2. 如果有 `Compacted`，序号小于 `keepFromSequence` 的内容用一条摘要代替；
3. assistant 消息里的每个工具调用后面**一定**跟着对应的 tool 消息：没有结果的补一条 `未执行：回合在执行这个工具之前结束了`（错误）。这条不变量保证了 OpenAI 兼容接口不会因为"有调用无结果"报 400。

### 6.2 实时进度 `LiveUpdate`（不落盘）

`TextDelta`、`ReasoningDelta`、`ToolCallStarted`、`ToolProgress`。它们只推给在线的 SSE 订阅者，完整内容最终会以 `AssistantMessage` / `ToolCallFinished` 落盘。前端在收到对应的持久化事件后，用它替换掉实时拼出来的内容。

---

## 7. 工具管线、拦截器与审批

### 7.1 Tool 接口

```java
public interface Tool extends Extension {
    String name();          // 模型看到的工具名，全局唯一
    String description();   // 做什么、什么时候用
    String parameters();    // 参数的 JSON Schema
    ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception;
}
```

`ToolContext` 提供：当前 `session()`、`turnId()`、`callId()`、`workspace()`、`cancel()`、`progress(message)`（实时显示在工具卡片上）、`delegate(agent, input)`（把活儿交给另一个 Agent）。

### 7.2 一次调用经过的路径（`ToolPipeline`）

```mermaid
flowchart LR
    A["模型给出 ToolCall"] --> B{"工具存在且<br/>ToolFilter 允许？"}
    B -- 否 --> E1["错误结果：没有这个工具，可用的有……"]
    B -- 是 --> C{"参数是合法 JSON？"}
    C -- 否 --> E2["错误结果：参数解析失败"]
    C -- 是 --> D["拦截器链（order 从小到大）"]
    D --> T["Tool.invoke"]
    T --> R["ToolResult"]
    D -. "不调用 chain.proceed 直接返回" .-> R
    T -. "抛 IllegalArgumentException" .-> E3["错误结果：参数错误：……"]
    T -. "抛其他异常" .-> E4["错误结果：工具执行失败：……"]
```

**工具失败不会中断回合。** 所有失败都变成 `ToolResult.error(...)` 交给模型，模型看到错误后可以自己修正参数重试。所以错误信息要**写给模型看**：说清楚错在哪、应该怎么改。唯一会向上抛的是 `CancelledException`。

`ToolFilter` 由 Agent 的角色文件决定（`tools` 白名单 / `disallowedTools` 黑名单），同时作用于"发给模型的工具列表"和"实际执行时的检查"。

### 7.3 三层护栏（`guardrails` 插件）

| 层 | 扩展点 / 服务 | 做什么 |
|---|---|---|
| 输入输出守卫 `InputOutputGuard` | `CONTENT_GUARD` | 输入超长或含敏感词 → 回合 `BLOCKED`；最终回答含敏感词 → 替换为拦截说明 |
| 工具守卫 `ToolGuard` | `TOOL_INTERCEPTOR`（order 0，最外层） | 被禁用的工具直接拒绝；`run_command` 的命令含敏感词直接拦截。拦截记为 `GuardBlocked(TOOL)` |
| 人工审批 `ApprovalDesk` | 服务 `ToolApprovals` | 工具在危险操作前调用 `approvals.request(...)`，阻塞等待用户在审批卡片上决定；超时视为拒绝；可以"信任本会话" |

审批流程：

```mermaid
sequenceDiagram
    participant Tool as RunCommandTool
    participant Desk as ApprovalDesk
    participant S as Session
    participant UI as 前端
    Tool->>Desk: request(ctx, "run_command", args, reason)
    Desk->>S: append ApprovalRequested(requestId, ..., timeoutSeconds)
    S-->>UI: SSE entry → 显示审批卡片
    UI->>Desk: POST /api/approvals/{requestId} {approved, trustSession}
    Desk->>S: append ApprovalResolved(requestId, approved, note)
    Desk-->>Tool: true / false
```

设计上**由工具自己决定什么时候需要审批**（`run_command` 只对白名单外的命令请求批准），而不是拦截器一刀切。需要审批的工具所在插件要在 `requires()` 里声明 `ToolApprovals`，这样审批能力不在时工具根本不会注册。

---

## 8. 模型层

```mermaid
classDiagram
    class ModelCatalog {
        +providers()
        +defaultModel() ModelId
        +configurationProblem()
        +resolve(ModelId) ResolvedModel
    }
    class ModelProvider {
        +name()
        +displayName()
        +models() List~ModelInfo~
        +unavailableReason()
        +open(model) ChatModel
    }
    class ChatModel {
        +stream(ChatRequest, CancellationToken) ChatStream
    }
    class ChatStream {
        +next() Optional~ChatChunk~
        +close()
        +collect(listener) ChatResponse
    }
    class ChatChunk {
        <<sealed>>
        TextDelta
        ReasoningDelta
        ToolCallDelta
        Finished
    }
    ModelCatalog --> ModelProvider : 汇总 MODEL_PROVIDER 扩展点
    ModelProvider --> ChatModel : open
    ChatModel --> ChatStream : stream
    ChatStream --> ChatChunk : 逐个拉取
```

- **模型标识**是 `服务商/模型`，例如 `deepseek/deepseek-chat`、`mock/echo`（`ModelId.parse`）。
- **`ChatModel` 只关心对话本身**：输入 `ChatRequest(systemPrompt, messages, tools, maxOutputTokens)`，输出拉取式的 `ChatStream`。它不知道界面、不知道会话；把增量转发给界面是调用方（`AgentLoop.forward`）的事。
- **拉取式流**：调用方 `while (next())` 逐个取片段，好处是背压天然、取消简单（`next()` 阻塞时被取消会抛 `CancelledException`）、不需要回调地狱。`collect()` 用 `ResponseAccumulator` 把片段拼成完整的 `ChatResponse`，工具调用片段按 `index` 归并。
- **默认模型选择**（`ProviderModelCatalog.defaultModel`）：settings.yaml 中的 `defaultModel` 可用就用它；否则选第一个可用服务商的第一个模型，`mock` 永远排最后兜底。所以**什么都不配也能跑**（用 Mock 模型）。
- `unavailableReason()` 用来在界面上提示"缺少 API Key"之类的问题，而不是等到调用时才报错。

`openai` 插件把 settings.yaml 里的每个服务商登记成一个 `OpenAiCompatibleProvider`。DeepSeek、通义、Kimi、GLM、Ollama 这些兼容 Chat Completions 的服务都只需要改配置。插件内部处理了 SSE 解析（`OpenAiChatStream`）、错误分类（`OpenAiErrors`）、空闲超时（`IdleWatch`）。

---

## 9. 系统提示词的组装

系统提示词不是一个大字符串，而是 `PROMPT_SECTION` 扩展点上的一组段落，`OrderedSystemPromptAssembler` 按 `order()` 从小到大渲染并拼接。**每次调用模型前都重新渲染**，所以段落可以包含时间、工作区、当前激活的技能等动态内容；`render` 返回 `Optional.empty()` 表示这一段本次不出现。

当前内置段落：

| order | 名字 | 来源插件 | 内容 |
|---|---|---|---|
| 0 | `identity` | `base-prompt` | 身份与行为规则（不罗列工具，工具列表随请求单独发送） |
| 100 | `environment` | `base-prompt` | 当前时间（精确到分钟，避免频繁破坏前缀缓存）、操作系统、工作区 |
| 150 | `memory` | `memory` | 本会话已记住的事实 |
| 200 | `instructions` | `base-prompt` | 当前 Agent 角色文件里的说明 |
| 300 | `skill-catalog` | `skills` | 技能清单（名字、用途、触发词） |
| 310 | `active-skills` | `skills` | 本回合命中触发词的技能全文 |

新增段落时挑一个不冲突的 `order` 即可。建议：稳定不变的内容放前面（利于模型服务端的前缀缓存），随回合变化的内容放后面。

---

## 10. 内置插件一览

`liharness-plugins/BuiltinPlugins.all()` 按以下顺序安装：

| id | 依赖（requires） | 提供 / 注册 | 说明 |
|---|---|---|---|
| `jsonl-store` | — | 服务 `SessionStore` | 会话存为 `plugins/jsonl-store/sessions/*.jsonl` |
| `mock` | — | `MODEL_PROVIDER` `mock` | 不联网的演示模型 `mock/echo`，测试与兜底用 |
| `openai` | `Credentials` | `MODEL_PROVIDER` × N | OpenAI 兼容服务商；无配置时预置 DeepSeek |
| `guardrails` | — | `CONTENT_GUARD`、`TOOL_INTERCEPTOR`、服务 `ToolApprovals`、`INSPECTOR` guardrails/tools | 三层护栏 |
| `time` | — | 工具 `get_time` | |
| `calculator` | — | 计算器工具 | |
| `weather` | — | 天气工具 | |
| `filesystem` | — | 读 / 写 / 改 / glob / grep 五个文件工具 | 路径限制在工作区内（`WorkspacePaths`） |
| `shell` | `ToolApprovals` | 工具 `run_command` | 白名单外的命令需要审批 |
| `web` | — | 工具 `web_fetch` | |
| `memory` | `Sessions` | 工具 `memory`、提示词段落、`INSPECTOR` | 状态由工具调用历史重放 |
| `todo` | `Sessions` | 工具 `todo`、`INSPECTOR` | 同上 |
| `subagent` | — | 工具 `subagent` | 委派给名为 `subagent` 的 Agent |
| `skills` | `Sessions` | 两个提示词段落、`INSPECTOR`、订阅 `SessionEntry` | 渐进式披露的 SKILL.md |
| `mcp` | — | 每个 MCP 工具注册为 `mcp__<服务器>__<工具>`、`INSPECTOR` | stdio MCP 客户端 |
| `compaction` | `Sessions`、`ModelCatalog` | 订阅 `TurnFinished`、`INSPECTOR` | 消息数超阈值时后台压缩 |
| `base-prompt` | — | 三个提示词段落 | |
| `agent-loop` | `ModelCatalog`、`ToolInvoker`、`SystemPromptAssembler` | `AGENT` × N（`default`、`subagent` + 角色文件） | 驱动 md 角色 |

另有 `memory-store`（内存 `SessionStore`，测试用）未默认安装。

---

## 11. 桌面外壳与前后端通信

### 11.1 启动流程

```mermaid
sequenceDiagram
    participant App as Tauri 应用
    participant Rust as backend.rs
    participant Java as Java 后端
    participant UI as React
    App->>Rust: 启动
    Rust->>Rust: 读 runtime/backend.json，回收上次残留的 Java 进程
    Rust->>Rust: 找空闲端口，生成随机令牌
    Rust->>Java: java -jar liharness-server.jar --spring.profiles.active=standalone<br/>--server.port=… --liharness.data-dir=…<br/>env LIHARNESS_TOKEN / LIHARNESS_PARENT_PID
    loop 最多 60 秒
        Rust->>Java: GET /api/health
    end
    Rust->>Rust: 写 runtime/backend.json（PID/端口/jar，不写令牌）
    Rust-->>UI: 连接信息（baseUrl + token）
    Note over Java: ParentProcessWatchdog：父进程退出 → 自己退出
    App->>Java: 关闭时 POST /api/admin/shutdown，5 秒后仍未退出则强杀
```

安全模型：后端只监听 `127.0.0.1`；每次启动生成新令牌，所有 `/api/**` 请求必须带 `Authorization: Bearer <token>`（`TokenAuthFilter`），令牌不落盘。前端用 Tauri HTTP 插件的 `fetch` 访问后端，不直接暴露执行命令的能力。

### 11.2 HTTP 接口

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/health` | 健康检查 |
| POST | `/api/admin/shutdown` | 优雅关闭 |
| GET / POST / DELETE | `/api/sessions` | 列表 / 新建 / 删除全部 |
| DELETE / PATCH | `/api/sessions/{id}` | 删除 / 重命名 |
| POST | `/api/sessions/{id}/clear` | 清空对话（追加 `HistoryCleared`） |
| GET | `/api/sessions/{id}/events?after=N` | **SSE**：会话事件流 |
| POST | `/api/sessions/{id}/turns` | 开始一个回合 `{input, agent}` → 202 `{turnId}` |
| DELETE | `/api/turns/{turnId}` | 停止回合 |
| GET | `/api/state?sessionId=` | 观测面板：所有 `Inspector` 的数据 + 正在运行的回合 |
| GET / PUT | `/api/plugins`、`/api/plugins/{id}` | 插件列表 / 启停 |
| GET | `/api/agents` | Agent 列表及缺少的依赖 |
| PUT | `/api/tools/{name}` | 禁用 / 恢复工具（写入 guardrails 配置） |
| POST | `/api/approvals/{requestId}` | 审批决定 |
| PUT / DELETE | `/api/mcp/servers/{id}` | 增删 MCP 服务器 |
| GET / PUT / DELETE / POST | `/api/models/...` | 模型列表、当前模型、推理强度、服务商增删改、测试连接 |

### 11.3 SSE 协议

一个会话一条长连接，两种事件：

```
event: entry
data: {"sessionId":"…","sequence":12,"at":"2026-12-01T04:00:00Z","agent":"default","type":"ToolCallFinished","event":{…}}

event: live
data: {"sessionId":"…","type":"TextDelta","update":{"text":"现在"}}

: ping            ← 每 15 秒一次心跳注释
```

- `entry` 的 `type` 是 `SessionEvent` 的类名，前端据此解释 `event` 字段（见 `desktop/src/state/transcript.ts` 的 `reduce`）；
- 连接建立时先订阅、再补发 `sequence > after` 的历史，按序号去重，**保证不丢不重**；断线后带上最后收到的序号重连即可；
- 所有发送都在单个调度线程上串行执行，不会和会话锁互相等待。

---

## 12. 配置与数据目录

```
~/.liharness/                     # dev profile 下是 ~/.liharness-dev/
├── settings.yaml                 # 所有非敏感配置
├── .credentials.yaml             # 密钥，权限 600，工具不可见
└── plugins/
    ├── jsonl-store/sessions/     # 会话文件
    ├── skills/                   # 技能：<名字>/SKILL.md 或 <名字>.md
    ├── agent-loop/agents/        # 自定义角色文件 *.md
    └── mcp/mock-mcp-server.py    # 演示用 MCP 服务器
```

`settings.yaml` 示例：

```yaml
defaultModel: deepseek/deepseek-chat
disabledPlugins: [weather]

plugins:
  openai:
    reasoningEffort: medium
    providers:
      - id: deepseek
        name: DeepSeek
        baseUrl: https://api.deepseek.com
        apiKeyEnv: DEEPSEEK_API_KEY      # 凭据文件里没有 Key 时读这个环境变量
        models: [deepseek-chat, deepseek-reasoner]
      - id: ollama
        baseUrl: http://localhost:11434/v1
        requiresKey: false
        models: [qwen3:8b]
  guardrails:
    maxInputLength: 4000
    sensitiveWords: [rm -rf, drop database]
    disabledTools: []
    approvalTimeoutSeconds: 120
  agent-loop:
    defaultMaxSteps: 50
    profileDirectories: [~/my-agents]
  compaction:
    threshold: 16
    keepRecent: 6
  mcp:
    servers:
      - id: github
        command: npx -y @modelcontextprotocol/server-github
        env:
          GITHUB_PERSONAL_ACCESS_TOKEN: ${credential:mcp.github}
```

`.credentials.yaml` 是扁平的键值，键以插件 id 为前缀：

```yaml
openai.deepseek: sk-xxxx
mcp.github: ghp_xxxx
```

规则：

- 每个插件的配置节就是 `plugins.<插件 id>`，插件内用 `context.config().bind(XxxSettings.class)` 绑定到 record；缺失字段为 null，在 record 的紧凑构造器里补默认值（参考 `GuardrailsSettings`）。
- 配置里可以写 `${credential:键}` 和 `${env:变量名}` 占位符。`bind` **不会**替换它们，插件在真正用到某个值时调用 `config().resolve(text)`，这样一项缺失不会拖累其他项。
- **密钥永远不写进 settings.yaml**：settings.yaml 可能被分享、同步、被 Agent 的文件工具读到。
- settings.yaml 被修改后（无论是界面还是手动编辑），调用 `reloadSettings()` 会只重启配置有变化的插件。通过程序写入会重新排版文件，**手写的注释不会保留**。

---

## 13. 扩展指南（按场景）

> 目前插件都是内置的：写好插件类后加到 `BuiltinPlugins.all()` 的列表里。外部 jar 热插拔属于后续里程碑（见第 16 节），但接口是同一套，现在写的插件将来不用改。

### 13.1 加一个工具

最常见的扩展。新建包 `com.pubbge.liharness.plugins.<功能名>`，一个 Tool + 一个 Plugin：

```java
/** 统计工作区里某个文件的行数。 */
final class LineCountTool implements Tool {

    @Override
    public String name() {
        return "count_lines";
    }

    @Override
    public String description() {
        return "统计工作区内一个文本文件的行数。用户问到文件有多长、多少行时使用。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"path":{"type":"string","description":"相对工作区的文件路径"}},"required":["path"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception {
        Path file = context.workspace().resolve(arguments.string("path")).normalize();
        if (!file.startsWith(context.workspace())) {
            return ToolResult.error("路径不能超出工作区");
        }
        if (!Files.isRegularFile(file)) {
            return ToolResult.error("文件不存在：" + arguments.string("path") + "。可以先用 fs_glob 查找文件名");
        }
        try (Stream<String> lines = Files.lines(file)) {
            return ToolResult.ok(file.getFileName() + " 共 " + lines.count() + " 行");
        }
    }
}

public final class LineCountPlugin implements Plugin {

    @Override
    public String id() {
        return "line-count";
    }

    @Override
    public String description() {
        return "统计文件行数";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new LineCountTool());
    }
}
```

然后在 `BuiltinPlugins.all()` 里加上 `new LineCountPlugin()`。

要点：

- **工具必须线程安全**，每次调用的状态放局部变量；
- 必填参数用 `arguments.string(...)`，缺失会自动变成"参数错误"交给模型；
- 错误用 `ToolResult.error(...)` 返回并**告诉模型怎么改**，而不是抛异常；
- 处理文件时用 `filesystem` 插件的 `WorkspacePaths` 那种方式做越界检查（上面是简化版）；
- 耗时操作定期调用 `context.progress("…")` 并检查 `context.cancel().throwIfCancelled()`；
- 工具名在全局唯一，同名会注册失败（插件进入 FAILED）。

### 13.2 加一个需要用户批准的工具

```java
public final class DeployPlugin implements Plugin {
    @Override public String id() { return "deploy"; }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ToolApprovals.class);   // 没有审批能力时不注册，避免绕过审批
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new DeployTool(context.service(ToolApprovals.class)));
    }
}

// DeployTool.invoke 里：
if (!approvals.request(context, name(), arguments.raw(), "将部署到生产环境")) {
    return ToolResult.error("用户没有批准这次部署");
}
```

### 13.3 加一个工具拦截器（横切逻辑）

适合超时、输出截断、审计日志、统一限流等对所有工具生效的逻辑：

```java
final class OutputTruncator implements ToolInterceptor {
    private static final int LIMIT = 20_000;

    @Override public String name() { return "output-truncator"; }
    @Override public int order() { return 100; }   // ToolGuard 是 0，越小越外层

    @Override
    public ToolResult intercept(ToolInvocation invocation, Chain chain) throws Exception {
        ToolResult result = chain.proceed(invocation);
        if (result.output().length() <= LIMIT) {
            return result;
        }
        return new ToolResult(result.output().substring(0, LIMIT) + "\n…（输出过长，已截断）", result.error());
    }
}
// apply 中：context.register(ExtensionPoints.TOOL_INTERCEPTOR, new OutputTruncator());
```

不调用 `chain.proceed` 而直接返回结果，就是"拦下这次调用"（参考 `ToolGuard`）。

### 13.4 给系统提示词加一段

```java
final class ProjectNotesSection implements PromptSection {
    @Override public String name() { return "project-notes"; }
    @Override public int order() { return 250; }

    @Override
    public Optional<String> render(PromptContext context) {
        Path notes = context.workspace().resolve("AGENTS.md");
        if (!Files.isRegularFile(notes)) {
            return Optional.empty();
        }
        try {
            return Optional.of("项目说明（来自 AGENTS.md）：\n" + Files.readString(notes));
        } catch (IOException e) {
            return Optional.empty();
        }
    }
}
```

`PromptContext` 里有 `agent`、`instructions`、`workspace`、`session`、`input`，可以按 Agent 或按本回合的事件决定是否输出。

### 13.5 加一个新 Agent 角色（不写代码）

在 `~/.liharness/plugins/agent-loop/agents/`（或 `profileDirectories` 指定的目录）下放一个 md 文件，重新启用 `agent-loop` 插件即可：

```markdown
---
name: reviewer
description: 评审代码改动，只读不写
model: deepseek/deepseek-reasoner    # 可选，不写则用全局默认模型
tools: [fs_read, fs_grep, fs_glob]   # 白名单，不写则不限制
disallowedTools: [run_command]       # 黑名单，优先于白名单
maxSteps: 20                          # 可选
---
你是一名严格的代码评审者。先通读改动涉及的文件，再按"正确性 → 可维护性 → 风格"的顺序给出意见。
每条意见给出文件路径和行号。
```

- 正文会作为 `instructions` 段落（order 200）进入系统提示词；
- 同名文件会覆盖内置角色（`default`、`subagent`）；
- 单个文件格式错误只会跳过它并记日志，不影响其他角色；
- 前端通过 `GET /api/agents` 拿到列表，开始回合时传 `agent` 字段选择。

### 13.6 组合多个 Agent（少量代码）

```java
public final class TeamPlugin implements Plugin {
    @Override public String id() { return "team"; }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.AGENT,
            Agents.sequence("team", "按规划、执行、评审的顺序完成任务", "planner", "coder", "reviewer"));
        context.register(ExtensionPoints.AGENT,
            Agents.parallel("panel", "三个视角分别回答", "optimist", "pessimist", "realist"));
        context.register(ExtensionPoints.AGENT,
            Agents.loop("polish", "反复润色直到评审通过", "editor", 3, r -> r.text().contains("LGTM")));
    }
}
```

`planner`、`coder` 等用 13.5 的 md 文件定义。组合出的 Agent 会自动把参与者填进 `dependsOn()`，缺任何一个时界面会提示、回合不会开始。

### 13.7 自定义编排 Agent（完全控制流程）

当 `sequence/parallel/loop` 不够用时，直接实现 `Agent`：

```java
final class TriageAgent implements Agent {
    record Plan(String category, List<String> subtasks) {}

    @Override public String name() { return "triage"; }
    @Override public String description() { return "先分类再分派，汇总结论"; }
    @Override public Set<String> dependsOn() { return Set.of("planner", "coder", "researcher"); }

    @Override
    public void run(AgentRun run) {
        Plan plan = run.delegate("planner", run.input(), Plan.class);   // 结构化输出，失败自动重试一次
        String worker = plan.category().equals("code") ? "coder" : "researcher";
        List<AgentResult> results = run.parallel(
            plan.subtasks().stream().map(t -> Delegation.of(worker, t)).toList());
        String summary = results.stream()
            .map(r -> r.succeeded() ? r.text() : "（失败：" + r.error() + "）")
            .collect(Collectors.joining("\n\n"));
        run.reply(summary);
    }
}
```

- `Agent` 实例同时服务多个会话，**状态只能放在 `run` 的局部变量里**；
- 想以非正常结局结束，调用 `run.endWith(outcome, reason)` 后返回；
- 取消时 `delegate` 会抛 `CancelledException`，不要吞掉它；
- 将来接入外部编排框架（如 Google ADK），也是写一个这样的 `Agent` 做适配。

### 13.8 接入新的模型服务

**兼容 OpenAI Chat Completions 的服务**：只改配置，不写代码。在 `plugins.openai.providers` 里加一项，Key 放进 `.credentials.yaml` 的 `openai.<id>`（或界面的"添加模型提供商"）。

**协议不兼容的服务**（比如 Anthropic Messages、Gemini）：写一个新插件，实现 `ModelProvider` + `ChatModel` + `ChatStream`：

```java
public final class AnthropicPlugin implements Plugin {
    @Override public String id() { return "anthropic"; }
    @Override public Set<Class<?>> requires() { return Set.of(Credentials.class); }

    @Override
    public void apply(PluginContext context) {
        Credentials credentials = context.service(Credentials.class);
        context.register(ExtensionPoints.MODEL_PROVIDER, new AnthropicProvider(credentials));
    }
}
```

实现时注意：

- `name()` 就是 `ModelId` 的服务商部分，不要和已有的重复；
- 缺 Key 时 `unavailableReason()` 返回说明，`open()` 抛 `ConfigurationException`；
- `ChatStream` 必须保证**正常结束时最后一个片段是 `ChatChunk.Finished`**；
- 工具调用按 `ToolCallDelta(index, id, name, arguments)` 分段发出，`id`/`name` 只在第一段出现；
- 思考过程用 `ReasoningDelta`，它不会被发回模型；
- `next()` 阻塞期间要响应 `CancellationToken`；
- 网络错误包装成 `ChatException`，可以参考 `OpenAiErrors` 做分类，让界面给出可操作的提示。

可以对照 `mock` 插件（最简实现）和 `openai` 插件（完整实现）来写。

### 13.9 换一种会话存储

实现 `SessionStore`（`create / append / list / load / delete`，必须线程安全、同一会话按追加顺序读回），以服务的形式提供：

```java
context.provide(SessionStore.class, new SqliteSessionStore(context.dataDirectory().resolve("sessions.db")));
```

`EventSourcedSessions` 每次操作都取服务表里当前生效的 `SessionStore`，所以切换存储插件不需要重启。多个存储插件同时启用时，后启动的那个生效。

### 13.10 在观测面板上加一块数据

```java
context.register(ExtensionPoints.INSPECTOR, new Inspector() {
    @Override public String name() { return "line-count"; }

    @Override
    public Object inspect(String sessionId) {
        return Map.of("calls", callCount.get());
    }
});
```

返回值会被序列化成 JSON，出现在 `GET /api/state` 的 `panels.<name>` 下。前端需要在 `desktop/src/observe/` 里加对应的展示组件；单块出错只会让这一块为 null，不影响其他面板。

### 13.11 订阅事件做后台任务

参考 `compaction` 插件：订阅 `SessionEntry`，在 `TurnFinished` 时把重活交给自己的线程池，并用 `onDispose` 关闭线程池：

```java
ExecutorService worker = Executors.newSingleThreadExecutor();
context.onDispose(worker::shutdownNow);
context.on(SessionEntry.class, entry -> {
    if (entry.event() instanceof SessionEvent.TurnFinished) {
        worker.execute(() -> doSomething(entry.sessionId()));
    }
});
```

### 13.12 把状态存在会话里（记忆 / 待办模式）

如果插件有"跟着会话走"的状态，不要自己建文件存，而是**让工具调用本身就是状态变更记录**，读取时用 `ToolCalls.succeeded(session, toolName)` 重放（参考 `MemoryState`、`TodoList`）。这样状态自动持久化、自动随清空对话而清空、子会话天然隔离。

### 13.13 新增一种会话事件

`SessionEvent` 是 sealed interface，新增事件需要同时修改：

1. `liharness-api` 的 `SessionEvent`：加一个 record；
2. `MessageProjection`：决定它是否、以及如何变成模型消息（默认忽略）；
3. JSONL 序列化（`JsonlSessionStore`）：确认新类型能写入并读回；
4. 前端 `desktop/src/state/transcript.ts` 的 `reduce` 和 `desktop/src/api/types.ts`：决定界面如何显示；
5. 如果影响观测时序图，还有 `desktop/src/state/trace.ts`。

由于事件日志只追加，**已有事件的字段不要删改**，只能新增可为空的字段，否则旧会话文件读不回来。

### 13.14 接入 MCP 服务器

不写代码：在 `plugins.mcp.servers` 里加一项（或在界面上添加），密钥用 `${credential:mcp.<id>}` 引用。每台服务器单独连接，一台失败只影响它自己，失败原因显示在 MCP 面板上；它的工具以 `mcp__<服务器 id>__<工具名>` 注册，和内置工具走同一条工具管线（同样受护栏和审批约束）。

---

## 14. 编码约定与常见坑

**约定**

- 注释用中文，只写"这段代码做什么"和"需要注意什么"，不写教程式的解释；
- 类名直接说明它代表什么（`ToolPipeline`、`EventSourcedSession`），避免 `Manager`、`Helper`、`Impl` 这类空洞后缀；
- 数据类型优先用 `record`，事件和片段用 `sealed interface`；
- 面向用户或模型的错误信息说清楚"哪里错了、怎么改"（`ConfigurationException` 的消息会直接显示在界面上）；
- 插件只依赖 `liharness-api`；`liharness-api` 不依赖任何框架。

**常见坑**

| 坑 | 正确做法 |
|---|---|
| 在 `Tool` / `Agent` / `PromptSection` 里用成员变量保存某次调用的状态 | 它们是单例、被并发调用，状态放局部变量或会话事件里 |
| 吞掉 `CancelledException` | 让它向上抛，内核据此把回合标为 CANCELLED |
| 工具出错时抛异常给用户看 | 返回 `ToolResult.error`，写给模型看 |
| 在 `SessionEntry` 监听器里调模型、读网络 | 监听器在持有会话锁的线程上执行，重活交给自己的线程池 |
| 依赖某个服务但没写进 `requires()` | `context.service()` 会直接抛异常；写进 `requires()` 后内核还会帮你处理依赖消失的情况 |
| 自己写反注册代码 | 通过 `PluginContext` 注册的东西停用时自动撤销；外部资源用 `onDispose` |
| 把 API Key 写进 settings.yaml | 放 `.credentials.yaml`，配置里用 `${credential:…}` 引用 |
| 在 `apply` 外缓存配置并期望热更新 | 配置变化时内核会重新调用 `apply`，在 `apply` 里读就够了 |
| 修改已有 `SessionEvent` 的字段 | 只追加新字段或新事件类型，保证旧会话能读回 |

---

## 15. 构建、运行与测试

环境：JDK 17、Node 20+、Rust（Tauri 2 依赖）。

```bash
# 构建后端 jar（桌面外壳默认从 backend/liharness-server/target/liharness-server.jar 启动）
./mvnw -q package -DskipTests

# 只跑后端（dev profile：端口 8765，令牌 dev-token，数据目录 ~/.liharness-dev）
./mvnw -pl backend/liharness-server spring-boot:run -Dspring-boot.run.profiles=dev
curl -H "Authorization: Bearer dev-token" http://127.0.0.1:8765/api/health

# 跑桌面应用（会自动拉起上面构建好的 jar）
cd desktop && npm install && npm run tauri dev
```

可以用环境变量 `LIHARNESS_JAVA`、`LIHARNESS_JAR` 指定 java 和 jar 的路径。

测试：

```bash
./mvnw test                # 后端
cd desktop && npm test     # 前端（vitest）
```

后端测试的分工：

| 测试 | 覆盖 |
|---|---|
| `runtime/.../PluginHostTest` | 插件按依赖启停、失败回滚、配置变化重新应用 |
| `runtime/.../TurnRunnerTest` | 回合调度、取消、并发限制 |
| `runtime/.../ToolPipelineTest` | 工具查找、参数错误、拦截器链 |
| `runtime/.../MessageProjectionTest` | 清空、压缩、补"未执行"结果 |
| `runtime/.../SettingsFileTest` | settings.yaml 读写 |
| `plugins/.../OpenAiChatModelTest` | OpenAI 兼容流的解析与错误分类 |
| `plugins/.../HarnessScenariosTest` | 用全部内置插件 + Mock 模型端到端跑界面上的示例问题 |

写新插件时，最省事的测试方式是仿照 `HarnessScenariosTest`：用 `@TempDir` 建一个 `Harness`，装上 Mock 模型和你的插件，直接调用 `harness.turns().start(...)`，然后检查会话事件：

```java
Harness harness = Harness.builder()
    .home(home)
    .workspace(workspace)
    .plugins(List.of(new MemoryStorePlugin(), new MockPlugin(), new BasePromptPlugin(),
        new AgentLoopPlugin(), new LineCountPlugin()))
    .start();
```

---

## 16. 当前限制

- **外部插件**：`Plugin` 要求无参构造器是为外部 jar 预留的，但独立类加载器、清单与版本检查、插件市场都还没实现，目前只能通过 `BuiltinPlugins` 内置；
- **settings.yaml 注释**：通过程序写入时会重新排版，手写注释会丢失；
- **技能 / 角色文件热加载**：修改后需要重新启用对应插件（`skills` / `agent-loop`）才会生效；
- **每个会话单独选模型**：目前 Agent 的模型来自角色文件或全局默认模型，会话级选择属于第二阶段的多模型管理；
- **MCP**：只支持 stdio 传输；
- **上下文估算**：`Tokens.estimate` 是近似值，压缩按消息数触发而不是按 token 水位。

相关阅读：`docs/adr/` 下的架构决策记录说明了 Tauri + Java、回环 HTTP + 令牌、拉取式模型流、JSONL 会话、配置目录等选择的原因。
