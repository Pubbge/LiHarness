# LiHarness 快速熟悉手册

> 本手册基于当前代码（`liharness-api / liharness-runtime / liharness-plugins / liharness-server` 四模块），目的是让你在最短时间内建立对全局的"心智模型"。
> 想从零把它写一遍，请看 [从零实现教程](tutorial/README.md)；想了解某一部分的细节，请看 [开发者指南](developer-guide.md)。
>
> 建议读法：**不要逐文件读接口**，先按本手册第 1~4 节建立全局感，再回到第 6 节的文件地图逐个精读。

---

## 0. 一句话理解这个项目

**LiHarness = 一个跑在桌面上的 AI Agent 运行框架**：

- 大模型外面包一层"运行时"（Harness）：组装上下文 → 调模型 → 执行工具 → 守护安全 → 管理会话与记忆。
- 设计原则：**一切皆插件**。内核只负责装载插件、记账和调度；模型服务商、工具、护栏、会话存储、系统提示词、Agent 都是插件，可以在运行时启停。
- 技术栈：Java 17 内核（纯 Java）+ Spring Boot 只做 HTTP 壳 + Tauri 2 桌面壳 + React 前端。

整个后端只有约 **1 万行 Java**，是一个"小而精、架构清晰"的项目。

---

## 1. 最重要的心智模型：插件 / 扩展点 / 扩展 / 服务

这是理解整个项目的**第一钥匙**。四个词，别搞混：

| 词 | 是什么 | 类比 | 例子 |
|---|---|---|---|
| **扩展点** `ExtensionPoint` | 内核预留的"插槽类别"，固定 7 种 | 插线板的一种接口 | "工具"这一类、"Agent"这一类 |
| **扩展** `Extension` | 插进插槽的一个具体东西，有 `name()` | 一个 U 盘 | `CalculatorTool`、`default` Agent |
| **插件** `Plugin` | 一个自包含模块，启动时往各种扩展点塞扩展 | 一个扩展坞 | `guardrails`、`filesystem` |
| **服务** `Service` | 同类型只有一个生效的单例能力 | （另一种机制，见下） | `SessionStore`、`ToolApprovals` |

**核心区别：扩展点 vs 服务**

- **扩展点**：同一类型**多个同时生效**。内核把它们串成列表/链一起用（所有工具、所有守卫、所有拦截器）。
- **服务**：同一类型**只有一个生效**，用栈管理（最后注册的生效，撤销后回退）。典型如"当前用哪个会话存储"。

**一个插件可以同时干三件事**（`apply(PluginContext)` 里）：

```java
context.register(ExtensionPoints.TOOL, new MyTool());   // 往"工具"扩展点塞扩展
context.provide(SomeService.class, impl);               // 提供一个单例服务
context.on(SomeEvent.class, listener);                  // 订阅事件
```

**7 个扩展点**（定义在 `api/kernel/ExtensionPoints.java`）：

| 扩展点 | 用途 |
|---|---|
| `MODEL_PROVIDER` | 模型服务商（openai、mock） |
| `TOOL` | 模型可调用的工具 |
| `TOOL_INTERCEPTOR` | 工具调用拦截器（审批、超时、禁用） |
| `PROMPT_SECTION` | 系统提示词段落 |
| `CONTENT_GUARD` | 输入/输出守卫 |
| `INSPECTOR` | 观测面板数据源 |
| `AGENT` | 可被选用/委派的 Agent |

**5 个内核服务**（`Harness` 启动时注册）：`Credentials`、`Sessions`、`ModelCatalog`、`ToolInvoker`、`SystemPromptAssembler`。
**插件提供的服务**：`SessionStore`（jsonlstore/memorystore）、`ToolApprovals`（guardrails）。

---

## 2. 一条主线走通全局：一个回合的完整生命周期

这是建立全局感的**第二钥匙**。用户发一句话，到 AI 回答完，中间发生了什么？跟这条线走一遍，你就把 80% 的模块串起来了。

```
① HTTP 请求进来
   POST /api/sessions/{id}/turns   →  TurnController.start

② TurnRunner.start（runtime/agent/TurnRunner.java）
   - 找到会话、找到 Agent、检查 Agent 的 dependsOn 是否齐全
   - 同一会话同一时刻只允许一个回合（单飞检查）
   - 创建 RunningTurn，丢到线程池异步执行

③ TurnExecution.execute（runtime/agent/TurnExecution.java）
   - 追加 TurnStarted 事件
   - 追加 UserMessage 事件（用户输入）
   - 用 ContentGuard 检查输入（命中就 BLOCKED，不调模型）
   - 创建 SessionAgentRun，调 agent.run(run)

④ AgentLoop.run（plugins/agentloop/AgentLoop.java）——"default" 就是它驱动的
   循环（最多 maxSteps 步）：
     a. 解析模型：models.resolve(...)  → ResolvedModel
     b. 组装系统提示词：SystemPromptAssembler.assemble(...)
     c. 拿工具定义：tools.specs(filter)  → 发给模型
     d. 拿历史消息：session.messages()  → MessageProjection 投影
     e. 调模型：model.model().stream(request).collect(...)  → ChatResponse
        （collect 一边把 TextDelta/ReasoningDelta 实时推给界面，一边拼完整回复）
     f. 追加 AssistantMessage 事件
     g. 没有工具调用 → 检查输出守卫 → 结束
        有工具调用 → 逐个 runTool

⑤ runTool → ToolPipeline.invoke（runtime/tool/ToolPipeline.java）
   - 按工具名查工具（不在或不允许 → 返回错误结果，不中断回合）
   - 解析参数（容忍模型写错，如数字写成字符串）
   - 依次经过 ToolInterceptor 链（审批、禁用、敏感词）
   - 执行工具，异常转成错误结果交给模型

⑥ 追加 TurnFinished 事件（含结局 + token 用量）
   → TurnRunner 释放回合、完成 outcome Future

⑦ 前端全程通过 SSE 收到进展
   GET /api/sessions/{id}/events  →  entry（持久化事件）+ live（实时进度）
```

**关键点**：整个过程**全部以事件形式写进会话日志**（事件溯源），前端只是订阅日志而已。

---

## 3. 四个模块与依赖方向

```
liharness-server   (Spring Boot 壳：REST + SSE)
      │ 依赖
      ├──► liharness-runtime   (内核：插件宿主 + 内核服务)
      │          │ 依赖
      │          └──► liharness-api   (契约：接口，只依赖 JDK)
      │
      └──► liharness-plugins  (内置插件：只依赖 api，不依赖 runtime)
```

| 模块 | 职责 | 依赖 |
|---|---|---|
| `liharness-api` | 插件与内核之间的**契约**（接口 + record），只依赖 JDK | JDK |
| `liharness-runtime` | **内核**：插件宿主、扩展注册表、会话、回合、工具管线 | api + jackson + snakeyaml |
| `liharness-plugins` | 18 个**内置插件**，全部是"往扩展点塞东西" | 只依赖 api |
| `liharness-server` | Spring Boot **壳**：把内核装起来、暴露 HTTP/SSE | runtime + plugins + spring |

**这条依赖方向是强制执行的**：父 pom 用 maven-enforcer 禁止 api/runtime/plugins 依赖 Spring，插件只能看到 api。这是本项目最值得学习的设计之一——**架构边界用构建工具锁死，而不是靠自觉**。

---

## 4. 18 个内置插件一览（`BuiltinPlugins.all()`）

安装顺序不重要，启动顺序由 `requires()` 决定。逐个一句话：

| 插件 | 干什么 |
|---|---|
| `jsonlstore` | 提供 `SessionStore`，会话存 JSONL 文件（默认存储） |
| `mock` | 提供 `mock/echo` 模型，不联网的兜底模型 |
| `openai` | 提供 OpenAI 兼容模型服务商（可配 baseUrl 接 DeepSeek 等） |
| `guardrails` | 输入/输出守卫 + 工具禁用 + 人工审批，提供 `ToolApprovals` |
| `time` | `get_time` 工具 |
| `calculator` | `calculator` 工具（四则运算） |
| `weather` | 天气工具（演示用） |
| `filesystem` | `read/write/edit_file/glob/grep` 五个文件工具 |
| `shell` | `run_command` 工具（执行命令，需审批） |
| `web` | `web_fetch` 工具 |
| `memory` | 记忆工具 + `Inspector` 面板 |
| `todo` | 待办清单工具 |
| `subagent` | `subagent` 工具（把子任务派给 subagent Agent） |
| `skills` | 技能系统（按触发词注入提示词） |
| `mcp` | 连接 MCP 服务器，桥接其工具 |
| `compaction` | 上下文压缩（长对话自动摘要） |
| `prompt`（BasePromptPlugin） | 提供基础系统提示词段落 |
| `agent-loop` | 注册 `default` 和 `subagent` 两个 Agent（模型⇄工具循环） |

> 另有 `memorystore`（内存会话存储）不在默认列表里，是可选的替代存储。

---

## 5. 术语速查表

| 术语 | 含义 |
|---|---|
| **会话 Session** | 一段连续对话，事件日志是唯一状态来源 |
| **回合 Turn** | 一次 Agent 运行的完整执行（用户发一句话 → 回答完） |
| **子会话 / 委派** | Agent 把任务交给另一个 Agent，在独立子会话里跑，只回传结论 |
| **事件 Event** | 会话日志里的一条记录（`SessionEvent`，sealed） |
| **投影 Projection** | 从事件日志推导出"发给模型的消息列表" |
| **模型 ModelId** | `服务商/模型` 形式的名字，如 `openai/gpt-4o` |
| **ResolvedModel** | 解析完成、可直接调用的模型（id + info + ChatModel） |
| **流 ChatStream** | 模型回复的拉取式流，一片片 `next()` |
| **TokenUsage** | 一次调用的 token 用量 |
| **守卫 ContentGuard** | 确定性检查（输入/输出） |
| **审批 Approval** | 危险操作前的人工确认（human-in-the-loop） |
| **压缩 Compaction** | 长对话把旧内容替换成摘要 |

---

## 6. 核心文件地图（按依赖方向读）

### 6.1 `liharness-api`（契约，先读这里）

**kernel/** —— 插件体系
- `Plugin.java` — 插件的 `apply(context)` 入口
- `PluginContext.java` — 插件与内核的唯一通道（register/provide/on/service）
- `Extension.java` — 所有扩展的基接口，只有 `name()`
- `ExtensionPoint.java` — 扩展点（按实例比较，防撞名）
- `ExtensionPoints.java` — 7 个扩展点常量
- `Extensions.java` — 某个扩展点的实时视图（all/find）
- `PluginConfig.java` — 插件配置读取（bind/resolve）
- `Registration.java` — 一次注册的句柄（close 撤销）

**session/** —— 会话与事件
- `SessionEvent.java` — 事件类型（sealed，全部事件在此定义）
- `Session.java` — 会话接口（append/publish/messages）
- `Sessions.java` — 会话入口（create/find/list/delete）
- `SessionStore.java` — 会话持久化抽象（插件提供）
- `TurnOutcome.java` — 回合结局枚举

**tool/** —— 工具
- `Tool.java` — 工具接口
- `ToolInvoker.java` — 工具调用入口（内核提供）
- `ToolInterceptor.java` — 拦截器链
- `ToolFilter.java` — Agent 能用哪些工具
- `ToolApprovals.java` — 人工审批服务

**llm/** —— 模型协议
- `ChatModel.java` / `ChatStream.java` — 模型调用/拉取式流
- `ChatChunk.java` — 流片段（sealed，4 种）
- `ChatResponse.java` / `ResponseAccumulator.java` — 片段拼成回复
- `Message.java` / `Role.java` — 消息与角色（USER/ASSISTANT/TOOL）
- `ModelId.java` / `ModelInfo.java` / `ModelCatalog.java` / `ModelProvider.java` / `ResolvedModel.java`

**agent/** —— Agent 与委派
- `Agent.java` — Agent 接口（run + dependsOn）
- `AgentRun.java` — 一次运行的上下文（session/input/workspace/cancel/delegate/reply）
- `Agents.java` — 组合 Agent（sequence/parallel/loop）
- `Delegation.java` / `AgentResult.java`

**其它**
- `cancel/CancellationToken.java` — 协作式取消令牌
- `prompt/` — 系统提示词段落接口
- `guard/ContentGuard.java` — 输入输出守卫
- `observe/Inspector.java` — 观测面板数据源

### 6.2 `liharness-runtime`（内核实现）

**kernel/** —— 插件宿主（重点）
- `Harness.java` — 装配入口：注册内核服务 + 装插件（**从这里开始读内核**）
- `PluginHost.java` — 插件生命周期（按依赖启动、配置变化重应用、失败隔离）
- `ExtensionRegistry.java` — 扩展注册表（按扩展点存列表）
- `ServiceRegistry.java` — 单例服务表（栈语义）
- `EventBus.java` — 进程内事件总线
- `PluginScope.java` / `ScopedPluginContext.java` — 插件的注册作用域

**agent/** —— 回合执行
- `TurnRunner.java` — 启动/取消回合（单飞、异步）
- `TurnExecution.java` — 执行一个回合（事件写入、结局判定）
- `SessionAgentRun.java` — `AgentRun` 实现（委派、并行、reply）

**session/** —— 事件溯源
- `EventSourcedSession.java` — 以事件日志为状态的会话
- `EventSourcedSessions.java` — `Sessions` 实现（可换存储）
- `MessageProjection.java` — 日志投影成模型消息（重点）

**tool/** —— `ToolPipeline.java`（查找→解析→拦截器链→执行）

**llm/** —— `ProviderModelCatalog.java`（汇总服务商、解析模型）

**config/** —— `SettingsFile.java` / `MapPluginConfig.java` / `CredentialsFile.java`

### 6.3 `liharness-plugins`（18 个插件，读一两个就懂套路）

- `agentloop/AgentLoop.java` — **最值得精读的插件**：模型⇄工具循环全在这
- `filesystem/FilesystemPlugin.java` — 一个插件登记多个工具的范例
- `guardrails/GuardrailsPlugin.java` — 一个插件往多个扩展点塞东西的范例
- `subagent/` + `mcp/` — 委派与外部协议接入的范例
- `openai/OpenAiChatStream.java` — 如何把 SSE 解析成 `ChatChunk`

### 6.4 `liharness-server`（Spring Boot 壳）

- `HarnessConfiguration.java` — 创建 Harness、装内置插件（Spring 只管装配）
- `LiHarnessServer.java` — 入口
- `ServerProperties.java` — 启动参数（dataDir/workspace/token/parentPid）
- `security/TokenAuthFilter.java` — 令牌鉴权（常量时间比较）
- `web/SessionController.java` — 会话 CRUD + SSE 事件流
- `web/TurnController.java` — 发起/取消回合
- `web/ModelController.java` — 模型设置
- `web/ControlController.java` — 插件/Agent/工具开关、审批、MCP
- `web/SessionEventStreams.java` — SSE 推送实现
- `web/SystemController.java` — 健康检查/优雅关闭

---

## 7. 几个关键设计决策（为什么这么设计）

1. **事件溯源会话**：会话日志只追加不修改，是唯一状态来源。发给模型的消息、界面显示、持久化文件，都由日志"投影"而来。好处：崩溃容忍、可重放、界面/模型/存储三方一致。

2. **拉取式流（`ChatStream.next()`）**：不用回调式流，调用方主动一片片拉。好处：背压自然、取消简单（阻塞的 `next()` 抛 `CancelledException`）。

3. **插件注册作用域 + 逆序撤销**：插件所有注册记进 `PluginScope`，停用时逆序撤销；一个插件 `apply` 失败只回滚自己，不影响别的。

4. **扩展点按实例比较**：`ExtensionPoint` 不重写 equals/hashCode，所以"同名不同实例"互不相干。内核的官方扩展点是单例常量，第三方自己造的扩展点不会撞名。

5. **配置懒替换（`bind` 不替换占位符，`resolve` 才替换）**：把"缺一个密钥"的爆炸范围从"整个插件启动失败"缩小到"用到那一个值时才失败"。

6. **插件只依赖 api**：用 maven-enforcer 锁死，保证插件作者只能看到契约，看不到内核实现——为将来加载外部插件铺路。

---

## 8. 动手练习（跟着做，比纯读快 3 倍）

1. **加一个工具**：照抄 `calculator` 插件，写一个"掷骰子"工具，注册进 `TOOL` 扩展点，`BuiltinPlugins.all()` 里加一行，跑 `HarnessScenariosTest` 验证。

2. **加一个 Agent**：用 `Agents.sequence` 组合出 `planner → coder → reviewer` 流水线，注册进 `AGENT` 扩展点，看它怎么串三个子 Agent。

3. **加一个插件**：写一个只提供 `Inspector` 的插件，理解"插件 = 往扩展点塞扩展"的最小形态。

4. **改一个守卫**：给 `guardrails` 的敏感词列表加一个词，验证输入被 `BLOCKED`。

5. **追一次委派**：在 `SessionAgentRun.delegate` 打断点，看子会话怎么创建、结果怎么回传。

---

## 9. 常见坑（读代码时容易卡住的地方）

- **`AgentRun` vs `Agent`**：`Agent` 是"能跑的实例"（无状态、线程安全），`AgentRun` 是"这一次运行的上下文"（所有状态在这）。别问"Agent 的状态存哪"——都存 `run` 里。

- **`bind` 不替换占位符**：`config().bind(MySettings.class)` 拿到的 record 里，`${credential:...}` 还是原样字符串，要 `config().resolve(...)` 才变真实值。

- **子回合不经过 `TurnRunner`**：委派的子回合在父线程上同步执行，不注册进 `byTurn/bySession`，取消靠 `cancel.child()` 令牌链向下传播。

- **`reply()` vs 直接 `session.append`**：`reply()` 是给"不调模型的组合 Agent"交卷用的轻量出口；真正调模型的 `AgentLoop` 直接 `append(AssistantMessage)`，因为它要记录 token 用量等完整信息。

- **`ToolCallDelta` 的归并**：`index` 是上游模型协议给的，不是本地生成的；相同 `index` 的片段由 `ResponseAccumulator` 用 `computeIfAbsent` 复用同一个 `PartialToolCall` 拼起来。

---

## 10. 建议的学习路径（30 分钟版）

1. 读第 1 节心智模型（10 分钟）——不理解这个，后面全白搭。
2. 读第 2 节回合生命周期（10 分钟）——把模块串起来。
3. 打开 `Harness.java` + `AgentLoop.java` 对照第 2 节读（10 分钟）——落到代码。
4. 之后按第 6 节文件地图，遇到不懂的再回来看第 5 节术语。
