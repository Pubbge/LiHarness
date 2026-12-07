# 架构总览

> 一句话：**Rust 外壳管进程，React 管界面，Java 后端是一个插件内核；模型、工具、护栏、存储、Agent 都是插件；会话是一份只追加的事件日志。**

本文讲全局结构。每一部分的细节见 [开发者指南](developer-guide.md)，插件机制见 [插件架构](plugin-architecture.md)。

## 1. 进程：三方各管一件事

```mermaid
flowchart LR
    subgraph app["桌面应用进程（Tauri 2）"]
        Rust["Rust 进程管家"]
        Web["WebView：React 控制台"]
    end
    Java["Java 后端进程<br/>Spring Boot，只监听 127.0.0.1"]
    Rust -- "启动：java -jar，传端口、数据目录、令牌、父进程号" --> Java
    Rust -- "健康检查 / 优雅关闭" --> Java
    Web -- "REST + SSE，带令牌（经 Tauri HTTP 插件发出）" --> Java
```

| 角色 | 负责 | 不负责 |
|---|---|---|
| Rust 进程管家（`desktop/src-tauri`） | 选端口、生成启动令牌、拉起后端、轮询健康检查、写运行记录、回收上次遗留的进程、退出时优雅关闭 | 任何智能体逻辑 |
| React 控制台（`desktop/src`） | 会话列表、对话与轨迹两个视图、审批卡片、设置页（模型、MCP、工具与权限、技能、插件） | 执行命令、读写文件（一律经过后端，受护栏约束） |
| Java 后端（`backend`） | 插件内核、会话、回合、模型调用、工具、护栏 | 窗口和本机界面能力 |

几个安全相关的约定：

- 后端只监听回环地址，所有 `/api` 请求必须带 `Authorization: Bearer <令牌>`，令牌每次启动随机生成，只通过环境变量传给后端，不写进运行记录。
- 后端带着外壳的进程号启动，外壳退出时，后端的父进程看门狗会让它跟着退出，不会留下孤儿进程。
- 外壳启动时会先结束上次遗留的后端进程（根据运行记录里的进程号和 jar 路径核对）。

## 2. 后端：四个模块

```mermaid
flowchart TB
    server["liharness-server<br/>Spring Boot：组装内核、HTTP / SSE"] --> runtime["liharness-runtime<br/>内核实现"]
    server --> plugins["liharness-plugins<br/>内置插件"]
    runtime --> api["liharness-api<br/>契约：只依赖 JDK"]
    plugins --> api
```

| 模块 | 内容 | 依赖 |
|---|---|---|
| `liharness-api` | 插件与内核之间的契约：`Plugin`、`PluginContext`、`ExtensionPoint`、`Tool`、`ChatModel`、`Session`、`Agent`、`CancellationToken`…… | 只有 JDK |
| `liharness-runtime` | 内核：`Harness`、`PluginHost`、扩展点注册表、服务表、事件总线、配置文件、会话、回合调度、工具管线、提示词组装 | api、Jackson、SnakeYAML |
| `liharness-plugins` | 18 个内置插件 | api、Jackson、SnakeYAML（测试时才依赖 runtime） |
| `liharness-server` | Spring Boot 外壳：创建 `Harness`、REST 与 SSE 接口、令牌过滤器、父进程看门狗 | runtime、plugins、Spring |

两条边界由 Maven 强制：

- **插件看不到内核实现**：plugins 只依赖 api，`import` 一个 runtime 里的类会编译失败。插件需要内核提供什么，就在 api 里定义接口。
- **只有 server 认识 Spring**：api、runtime、plugins 声明了 `maven-enforcer-plugin`，一旦依赖 Spring 构建就失败。内核因此可以直接在单元测试里 `Harness.builder()...start()` 跑起来。

## 3. 内核：`Harness`

`Harness` 是一个运行中的实例，Spring 只负责创建它、在退出时关闭它。它由这些部分组成：

```mermaid
flowchart TB
    subgraph Harness
        Host["PluginHost<br/>安装、启停插件"]
        Ext["扩展点注册表<br/>可以有多个"]
        Svc["服务表<br/>每种只有一个生效"]
        Bus["事件总线"]
        Cfg["settings.yaml / .credentials.yaml"]
        Turns["TurnRunner<br/>回合调度"]
    end
    P["插件"] -- "register / provide / on" --> Host
    Host --> Ext
    Host --> Svc
    Host --> Bus
```

| 概念 | 是什么 | 例子 |
|---|---|---|
| 插件 | 可以运行时启停的能力单元 | `openai`、`filesystem`、`guardrails` |
| 扩展点 | 可以同时挂多个实现的插槽 | 模型服务商、工具、工具拦截器、提示词段落、内容守卫、观测面板、Agent |
| 服务 | 同一时刻只有一个生效的单例，参与依赖计算 | `Sessions`、`ModelCatalog`、`ToolInvoker`、`SystemPromptAssembler`、`ToolApprovals`、`SessionStore` |
| 作用域 | 每个插件一份，记录它注册过的一切；停用时按逆序全部撤销 | — |

内核自己提供的服务（`Sessions`、`ModelCatalog`、`ToolInvoker`、`SystemPromptAssembler`、`Credentials`）和插件提供的服务放在同一个服务表里，对插件来说没有区别。详见 [插件架构](plugin-architecture.md)。

## 4. 会话：一份只追加的事件日志

后端不保存"对话"，只按顺序追加发生过的事件，永远不修改：

| 事件 | 何时追加 |
|---|---|
| `TurnStarted` / `TurnFinished` | 回合开始 / 结束，两者一一对应；结束时记录结局（完成、取消、失败、被拦截、达到最大步数……）和用量 |
| `UserMessage` | 用户的输入 |
| `ModelCalled` | 即将调用模型，记录模型和上下文构成 |
| `AssistantMessage` | 模型说完一次，包括正文、思考过程、工具调用、用量 |
| `ToolCallFinished` | 一次工具调用结束，包括结果和耗时 |
| `ApprovalRequested` / `ApprovalResolved` | 请求用户审批 / 用户的决定 |
| `GuardBlocked` | 输入、输出或工具调用被护栏拦截 |
| `SkillActivated` | 技能全文被注入本回合 |
| `DelegationStarted` / `DelegationFinished` | 委派给子代理（在子会话里执行） |
| `Compacted` | 较早的内容被压缩成摘要 |
| `HistoryCleared` / `Renamed` | 用户清空对话 / 重命名 |

其他一切都是这份日志的投影：

```mermaid
flowchart LR
    Log["会话事件日志"] -- "MessageProjection" --> Model["发给模型的消息"]
    Log -- "SSE 推送" --> UI["界面：对话、工具卡片、时序图"]
    Log -- "SessionStore" --> Disk["JSONL 文件，一行一条事件"]
```

模型逐字输出的片段不进日志，而是作为 `LiveUpdate`（正文片段、思考片段、工具开始、工具进度）只推给当时在线的订阅者；对应的 `AssistantMessage` 到达后，前端用正式内容替换草稿。

每条事件有连续的序号。前端订阅 `GET /api/sessions/{id}/events` 时带上"已收到的最大序号"，后端先订阅、再补发历史、再按序号去重，保证不丢不重。所以刷新页面、切换会话、断线重连后，输出都能接着显示。

## 5. 一个回合

```mermaid
sequenceDiagram
    participant UI as 前端
    participant TR as TurnRunner
    participant TE as 回合线程
    participant AG as Agent（agent-loop）
    participant S as 会话
    UI->>TR: POST /api/sessions/{id}/turns
    TR-->>UI: 202 {turnId}
    TR->>TE: 在回合线程池上执行
    TE->>S: TurnStarted、UserMessage（输入守卫拦截时记 GuardBlocked）
    TE->>AG: run(AgentRun)
    loop 直到模型不再调用工具，或达到最大步数
        AG->>S: ModelCalled
        AG-->>UI: 正文 / 思考片段（LiveUpdate）
        AG->>S: AssistantMessage
        AG->>S: 每个工具调用：拦截器 → 执行（命令类工具先请求审批）→ ToolCallFinished
    end
    TE->>S: TurnFinished
    S-->>UI: 每条事件都通过 SSE 推送
```

- **发起和观看解耦。** 发起回合的请求立即返回回合 id，回合在后端独立运行，前端断开不影响它。同一个会话同一时刻只能有一个回合。
- **内核负责回合的外壳，Agent 负责中间。** `TurnExecution` 追加开始和结束事件、处理取消和异常；"调用模型 → 执行工具"的循环由 `agent-loop` 插件注册的 Agent 完成。Agent 本身也是扩展点，大多数 Agent 只是一个角色文件（md），由同一个循环驱动。
- **取消是协作式的。** 每个回合一个 `CancellationToken`。点停止时（`DELETE /api/turns/{id}`）令牌被取消，回调立刻关闭正在读的模型连接；循环在每一步之前检查令牌。
- **工具出错不中断循环。** 参数错误、工具异常、被护栏拦截，都变成工具结果交给模型，让它自己修正。

## 6. 配置与数据目录

```
<数据目录>/
├── settings.yaml          默认模型、停用的插件、每个插件的配置（plugins.<插件 id>）
├── .credentials.yaml      API Key 等密钥，权限 600，工具读不到
└── plugins/<插件 id>/     每个插件专属的数据目录：会话文件、技能、角色文件、MCP 演示服务器……
```

| 启动方式 | 数据目录 |
|---|---|
| 桌面应用 | 应用数据目录（macOS：`~/Library/Application Support/com.pubbge.liharness`） |
| `--spring.profiles.active=dev` | `~/.liharness-dev` |
| 其他 | `~/.liharness`，可用 `--liharness.data-dir` 修改 |

设置页和 `settings.yaml` 改的是同一份配置；配置变化后，只有配置发生变化的插件会被重新应用。工作区（工具可以访问的目录）默认是用户主目录，可以用 `--liharness.workspace` 修改。

## 7. 前后端接口

| 接口 | 用途 |
|---|---|
| `GET /api/health`、`POST /api/admin/shutdown` | 健康检查、优雅关闭（外壳使用） |
| `GET/POST/DELETE /api/sessions`、`PATCH /api/sessions/{id}`、`POST /api/sessions/{id}/clear` | 会话列表、新建、删除、重命名、清空 |
| `GET /api/sessions/{id}/events` | 订阅会话事件（SSE） |
| `POST /api/sessions/{id}/turns`、`DELETE /api/turns/{id}` | 发起回合（可以带已上传附件的 id）、停止回合 |
| `POST /api/attachments`、`DELETE /api/attachments/{id}` | 上传聊天附件（存在数据目录的 `attachments/` 下）、删除还没发出去的附件 |
| `POST /api/skills`、`DELETE /api/skills/{name}` | 上传技能（`.md` 或含 SKILL.md 的 `.zip`）、删除技能，立即生效 |
| `POST /api/approvals/{requestId}` | 批准或拒绝工具调用 |
| `GET/PUT/DELETE /api/models/...`、`POST /api/models/test` | 模型概览、切换模型、推理强度、管理服务商、测试连接 |
| `GET /api/state`、`GET /api/plugins`、`PUT /api/plugins/{id}` | 各插件的观测数据（轨迹视图和设置页使用）、插件列表、启停插件 |
| `GET /api/agents`、`PUT /api/tools/{name}`、`PUT/DELETE /api/mcp/servers/{id}`、`POST /api/mcp/reconnect` | Agent 列表、禁用工具、管理 MCP 服务器（stdio / Streamable HTTP / SSE；环境变量和请求头的值存进凭据文件）、重新连接全部服务器 |
