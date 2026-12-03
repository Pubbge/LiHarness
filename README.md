<div align="center">

# LiHarness

**一切皆插件的桌面 AI Agent Harness**

Java 插件内核 · Tauri 2 原生外壳 · React 本地控制台

[![Version](https://img.shields.io/badge/version-0.1.0-orange)](CHANGELOG.md)
[![Java](https://img.shields.io/badge/Java-17-007396?logo=openjdk)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.1-6DB33F?logo=springboot)](https://spring.io/projects/spring-boot)
[![Tauri](https://img.shields.io/badge/desktop-Tauri%202-24c8db?logo=tauri)](https://v2.tauri.app/)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

[这是什么](#这是什么) · [功能](#功能) · [快速开始](#快速开始) · [架构](#架构) · [从零实现教程](docs/tutorial/README.md) · [文档](docs/README.md)

</div>

---

## 这是什么

LiHarness 是一个跑在桌面上的 **AI Agent Harness**，同时也是一套从零把它写出来的教程。

Harness 是包在大模型外面的那层运行时：组装上下文、调用模型、执行工具、守住安全边界、管理会话。模型负责"想"，Harness 负责"让它能做事，并且做得安全、可观察"。

LiHarness 的核心设计是**一切皆插件**：

- 内核只提供插件宿主、扩展点、服务表、会话和回合调度；
- 模型服务商、工具、护栏、会话存储、系统提示词、Agent 本身，都是插件；
- 插件可以在运行时停用和启用，停用时它注册过的一切自动撤销；
- 插件之间通过"服务"协作，依赖的服务不在时，内核自动等待或停用。

## 功能

| 能力 | 说明 |
|---|---|
| 模型 | 任意 OpenAI 兼容服务（DeepSeek、GLM、Kimi、通义、Ollama……），流式输出、思考过程、推理强度；没有 Key 时用不联网的 Mock 模型 |
| 设置页 | 按服务商管理模型，测试连接；输入框旁按服务商分组选择模型 |
| 会话 | 每个会话是一份只追加的事件日志，存成 JSONL 文件；刷新、重启不丢，断线续传 |
| Agent Loop | "调用模型 → 执行工具 → 再调用模型"的循环，最大步数、取消、空闲超时 |
| 工具 | 时间、计算器、天气（演示）、文件读写 / 编辑 / 查找 / 搜索、执行命令、抓取网页 |
| 护栏 | 输入输出守卫、敏感词、禁用工具；只读白名单外的命令必须在界面上人工批准 |
| 上下文 | 插件贡献的系统提示词段落、跨轮记忆、待办清单、对话过长时自动压缩 |
| 技能 | `SKILL.md` 说明书按需注入，清单常驻、全文按需 |
| 多 Agent | 用一个 md 文件定义角色；`subagent` 工具把子任务委派给子会话 |
| MCP | 通过 stdio 接入 MCP 服务器，设置页里点一下就能连上常用服务器（文件系统、记忆、网页抓取、Git……），它的工具和内置工具走同一条管线 |
| 可观测 | "轨迹"视图：统计数字、执行时间线、时序图、按回合分组的步骤明细；上下文用量；一键导出会话日志 |

## 快速开始

需要 JDK 17、Node.js 20+、Rust stable，以及 [Tauri 2 的系统依赖](https://v2.tauri.app/start/prerequisites/)。

```bash
# 1. 构建后端（桌面外壳会从 backend/liharness-server/target/ 启动这个 jar）
./mvnw -q package -DskipTests

# 2. 启动桌面应用，它会自动拉起后端
cd desktop
npm install
npm run tauri dev
```

打开后不需要任何配置就能对话：默认是不联网的 Mock 模型。在"设置 → 模型"里给某个服务商填上 API Key、点"测试连接"，再在输入框旁边的模型选择器里选它，就换成了真实模型。

只想调试后端时，可以单独启动（dev 模式：端口 8765，令牌 `dev-token`，数据目录 `~/.liharness-dev`）：

```bash
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev
curl -H "Authorization: Bearer dev-token" http://127.0.0.1:8765/api/health
```

运行测试：

```bash
./mvnw test              # 后端
cd desktop && npm test   # 前端
```

更多细节见 [快速熟悉手册](docs/quickstart.md) 和 [开发者指南](docs/developer-guide.md)。

## 架构

```mermaid
flowchart LR
    subgraph desktop["桌面应用（Tauri 2）"]
        Rust["Rust 进程管家<br/>启动 / 健康检查 / 回收"]
        UI["React 控制台<br/>对话、轨迹、设置"]
    end
    subgraph backend["Java 后端进程"]
        Server["server<br/>Spring Boot：HTTP + SSE"]
        Runtime["runtime<br/>插件内核、会话、回合"]
        Plugins["plugins<br/>18 个内置插件"]
        API["api<br/>插件契约（纯 Java）"]
    end
    Rust -- "java -jar + 启动令牌" --> Server
    UI -- "REST + SSE（本机回环）" --> Server
    Server --> Runtime --> API
    Server --> Plugins --> API
```

- **桌面外壳只管进程和界面。** 智能体逻辑全部在 Java 后端；Rust 负责拉起后端、传入端口和令牌、退出时回收进程。
- **后端分四个模块。** `api` 是插件契约，只依赖 JDK；`runtime` 实现内核；`plugins` 是内置插件，只能看到 `api`；`server` 是唯一认识 Spring 的模块。依赖方向由 Maven 强制。
- **会话是事件日志。** 回合的每一步都追加成事件，发给模型的消息、界面上的对话和时序图、磁盘上的文件，都从同一份日志投影出来。

详见 [架构总览](docs/architecture.md) 和 [插件架构](docs/plugin-architecture.md)。

## 仓库结构

```
backend/
  liharness-api/       插件契约：Plugin、ExtensionPoint、Tool、ChatModel、Session……
  liharness-runtime/   内核：PluginHost、服务表、会话、回合调度、工具管线、配置文件
  liharness-plugins/   内置插件：模型、工具、护栏、存储、提示词、技能、子代理、MCP、压缩
  liharness-server/    Spring Boot：REST 与 SSE 接口、令牌校验、父进程看门狗
desktop/
  src/                 React 前端
  src-tauri/           Rust 外壳：后端进程管家
docs/
  tutorial/            从零实现教程（第 00–17 章）
  adr/                 架构决策记录
```

## 从零实现教程

[docs/tutorial](docs/tutorial/README.md) 带你从一个只有骨架的工程开始，一章一章把 LiHarness 写出来：先用 `HttpClient` 直接调模型，再一步步抽出接口、引入插件内核、会话事件日志、工具、护栏、技能、多 Agent 和 MCP。每一章都有对应的分支，可以随时对照。

## 文档

| 文档 | 内容 |
|---|---|
| [快速熟悉手册](docs/quickstart.md) | 30 分钟建立整体印象：心智模型、一个回合的生命周期、文件地图 |
| [开发者指南](docs/developer-guide.md) | 每个部分的详细说明，以及"我要加一个能力该改哪里" |
| [架构总览](docs/architecture.md) | 进程、模块、内核、会话与回合 |
| [插件架构](docs/plugin-architecture.md) | 插件、扩展点、服务、作用域、生命周期，以及怎么写一个插件 |
| [技术选型](docs/tech-stack.md) | 用了什么、为什么 |
| [路线图](docs/roadmap.md) | 已完成的和接下来要做的 |
| [架构决策记录](docs/adr/README.md) | 每个关键决定的背景和取舍 |

## 参与贡献

欢迎提 Issue 和 PR，见 [参与贡献](CONTRIBUTING.md)。安全问题请按 [安全策略](SECURITY.md) 私下报告。

## 许可证

[MIT](LICENSE)
