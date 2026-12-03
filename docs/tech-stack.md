# 技术选型

> 用了什么，为什么。

## 总览

| 层 | 选择 | 一句话理由 |
|---|---|---|
| 后端语言 | **Java 17**（LTS） | 熟悉、企业环境普遍支持；`record`、`sealed interface` 足够表达协议和事件 |
| 应用框架 | **Spring Boot 3.4.1**，只用在 `liharness-server` | REST、SSE、配置、优雅关闭现成可用；内核和插件不依赖它 |
| 构建 | **Maven 多模块 + Maven Wrapper** | 模块边界由构建强制；Wrapper 保证每个人用同一版本 |
| 存储 | **JSONL 文件**（会话）+ **YAML**（`settings.yaml`、`.credentials.yaml`） | 访问模式只有"追加"和"整体读出"；零依赖、可直接查看和手改 |
| 桌面外壳 | **Tauri 2（Rust）** | 原生进程管理，安装包远小于 Electron |
| 前端 | **React 19 + TypeScript + Vite**，状态用 **zustand** | 生态成熟；Markdown 渲染和时序图是自己写的轻量组件 |
| 前后端通信 | **本机 HTTP：REST + SSE，带启动令牌** | 标准协议，能用 curl 调试，能写测试 |
| 测试 | **JUnit 5**（后端）、**Vitest**（前端） | 内核不依赖 Spring，直接 `new` 出来测；前端测"事件 → 界面"的投影 |

## 1. 为什么是"Tauri 外壳 + Java 后端"

| 方案 | 取舍 |
|---|---|
| ✅ Tauri 2 + Java 子进程 | 智能体逻辑全部在 Java；Rust 只做进程管家；界面用 React |
| Electron + Java | 多一个 Node 运行时，安装包大，相比 Tauri 没有实质收益 |
| JavaFX / Compose Desktop | 单进程单语言，但放弃 React 生态，聊天界面、Markdown、时序图都要重做 |
| 纯 Web（浏览器访问） | 没有进程管理等原生能力；不过后端接口和 Web 完全兼容，以后可以同时支持 |

Tauri 的后端只能是 Rust，所以 Java 以**独立子进程**运行，由 Rust 负责启动、健康检查和回收。详见 [ADR-0001](adr/0001-tauri-shell-java-backend.md)、[ADR-0005](adr/0005-rust-process-manager.md)。

## 2. 为什么通信用本机 HTTP（REST + SSE）

| 方案 | 取舍 |
|---|---|
| ✅ 本机 HTTP + SSE + 令牌 | 标准鉴权、日志、测试工具都现成；同一个后端可以服务桌面、命令行，以后也能部署成团队服务 |
| stdio JSON-RPC | 适合一个父进程独占一个子进程（LSP、MCP）；调试和多客户端都不方便 |
| gRPC | WebView 里需要额外的 grpc-web 代理，收益不大 |
| WebSocket | SSE 已经满足"服务端推送 + 普通请求"，更简单，断线续传用序号就能做 |

前端通过 **Tauri HTTP 插件**发请求（请求由 Rust 发出，不受浏览器跨域限制），后端因此不需要开放 CORS。详见 [ADR-0002](adr/0002-loopback-http-sse-token.md)。

## 3. 为什么只有 server 用 Spring

内核要能在单元测试、评测程序里直接跑；插件作者只应该依赖一个很小的契约模块。如果内核或插件接口里出现 Spring 注解或 `ApplicationContext`，它们就被绑在 Spring 和它的版本上了。

- `liharness-api`：只依赖 JDK，是插件与内核之间的契约；
- `liharness-runtime`、`liharness-plugins`：纯 Java，只引入 Jackson 和 SnakeYAML，日志用 JDK 自带的 `System.Logger`（在 Spring Boot 里运行时会被桥接到 Logback）；
- `liharness-server`：Spring Boot 负责 HTTP、SSE、配置绑定和进程生命周期，把 `Harness` 当作一个普通对象创建和关闭。

前三个模块声明了 `maven-enforcer-plugin`，一旦依赖 Spring 构建就失败。

插件内核（运行时启停、作用域撤销、按依赖调和）为什么不直接用 Spring 容器来做，见 [ADR-0013](adr/0013-everything-is-a-plugin.md)。

## 4. Java 17 的取舍

| 特性 | 可用 | 本项目用法 |
|---|---|---|
| `record` | ✅ | 协议类型、事件、配置 |
| `sealed interface` | ✅ | `SessionEvent`、`LiveUpdate`、`ChatChunk` 等封闭的类型层次 |
| `instanceof` 模式匹配 | ✅ | 事件分发 |
| 文本块 `"""` | ✅ | 提示词、工具参数的 JSON Schema |
| `switch` 模式匹配 | ❌（17 里是预览特性） | 用 `if (x instanceof Foo f)` 代替 |
| 虚拟线程 | ❌（21 才正式） | 回合用守护线程池执行 |
| `java.net.http.HttpClient` | ✅ | 调用模型 API（流式）、抓取网页 |
| `ProcessHandle` / `ProcessBuilder` | ✅ | 父进程看门狗、执行命令、启动 MCP 服务器 |

## 5. 依赖清单

### 后端

| 依赖 | 模块 | 用途 |
|---|---|---|
| `spring-boot-starter-web` | server | REST、SSE（`SseEmitter`） |
| `jackson-databind` | runtime、plugins | JSON：模型协议、会话事件、配置绑定 |
| `jackson-datatype-jsr310` | plugins | 会话事件里的时间字段写入 JSONL |
| `snakeyaml` | runtime、plugins | `settings.yaml`、`.credentials.yaml`、`SKILL.md` 和角色文件的 front matter |
| JUnit 5 / `spring-boot-starter-test` | 全部 | 测试 |

会话存储、技能、MCP 客户端都没有引入新依赖：JSONL 文件、`ProcessBuilder` 和 Jackson 就够了。

### 桌面

| 依赖 | 用途 |
|---|---|
| `tauri` 2 | 外壳 |
| `tauri-plugin-http` / `@tauri-apps/plugin-http` | 前端经 Rust 发 HTTP 请求 |
| `tauri-plugin-opener` | 打开外部链接 |
| `reqwest`（Rust） | 健康检查轮询、优雅关闭 |
| `uuid`（Rust） | 生成启动令牌 |
| `react` 19、`zustand` | 界面与状态 |
| `vite`、`typescript`、`vitest` | 构建与测试 |

## 6. 版本基线

| 项 | 版本 |
|---|---|
| JDK | 17 |
| Spring Boot | 3.4.1 |
| Maven | 3.9+（通过 Wrapper） |
| Node.js | 20 LTS 及以上 |
| Rust | stable |
| Tauri | 2 |
