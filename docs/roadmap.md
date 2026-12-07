# 路线图

## 已完成：v0.1.0

一个能日常使用的桌面 Agent，后端是一切皆插件的内核。每一项都对应 [从零实现教程](tutorial/README.md) 的一章。

| 章 | 内容 |
|---|---|
| [00](tutorial/00-starting-point.md) | 工程骨架：Maven 多模块、Spring Boot、Tauri 外壳、Rust 进程管家、令牌校验 |
| [01](tutorial/01-call-model.md)–[02](tutorial/02-streaming.md) | 调用 OpenAI 兼容接口，流式输出与思考过程 |
| [03](tutorial/03-model-interface.md) | 模型接口与 Mock 模型，拆出 api / plugins 模块 |
| [04](tutorial/04-cancel-and-errors.md) | 取消令牌、错误分类、空闲超时 |
| [05](tutorial/05-plugin-kernel.md) | 插件内核：插件、扩展点、服务、作用域、运行时启停 |
| [06](tutorial/06-settings.md) | `settings.yaml` 与 `.credentials.yaml`，设置页与模型选择器 |
| [07](tutorial/07-sessions.md) | 会话事件日志、Agent 扩展点、完整版前端 |
| [08](tutorial/08-tools.md) | 工具与 Agent Loop |
| [09](tutorial/09-jsonl-store.md) | 会话持久化：JSONL 文件 |
| [10](tutorial/10-files-and-web.md) | 文件、网页工具与工作区边界 |
| [11](tutorial/11-guardrails.md) | 护栏与人工审批，执行命令 |
| [12](tutorial/12-prompt-memory-todo.md) | 系统提示词段落、记忆、待办 |
| [13](tutorial/13-skills.md) | 技能 |
| [14](tutorial/14-compaction.md) | 上下文压缩 |
| [15](tutorial/15-agents.md) | 多 Agent：角色文件、委派与组合 |
| [16](tutorial/16-mcp.md) | MCP：接入外部工具 |
| [17](tutorial/17-testing.md) | 测试与对照参考答案 |

## 已知问题

- **子进程会继承后端的环境变量**，其中包括启动令牌 `LIHARNESS_TOKEN`。执行命令（`run_command`）和 MCP 服务器启动时，应当去掉 `LIHARNESS_` 开头的变量。
- **通过程序写入 `settings.yaml` 时会重新排版**，手写的注释会丢失。
- **技能和角色文件不会热加载**，修改后需要停用再启用对应插件（`skills` / `agent-loop`）。
- **上下文估算是近似值**，压缩按消息数触发，而不是按 token 水位。

## 接下来

### 外部插件

让别人写的插件 jar 放进目录就能加载，这是"一切皆插件"的下一步：

- 每个插件独立的类加载器，插件清单（id、版本、依赖的 api 版本），安装时检查兼容性；
- 扩展名按"插件 id + 名字"做命名空间，第三方插件之间不再因为重名冲突；
- 权限声明：插件需要读哪些扩展点、能不能执行命令、能不能联网，安装时由用户确认；
- 界面里安装、启停、卸载插件；之后是插件目录与下载、SHA-256 校验。

### 模型

- 每个会话单独选择模型；
- 更多协议：Anthropic、Gemini 的原生接口，或者把 Spring AI 包装成一个模型服务商；
- 可选的备用模型：主模型不可用时自动切换。

### Agent 与编排

- 接入外部编排框架（如 Google ADK）：写一个适配用的 `Agent` 实现，见 [ADR-0009](adr/0009-external-orchestration-via-adapters.md)；
- MCP 的 Streamable HTTP 传输。

### 发布

- ✅ 用 jlink 生成精简的 JRE，和后端 jar 一起打进 Tauri 安装包，用户不需要安装 Java。在 `desktop` 目录执行 `npm run package`，详见 [README 的打包章节](../README.md#打包成双击即用的应用)；
- macOS、Windows、Linux 三平台 CI；
- 评测集：用固定的问题集合跑回归，输出通过率。

### 以后再说

- 原生能力：目录选择、系统通知、登录 shell 的 PATH；
- 团队服务器模式：同一个后端供多人使用；
- 升级到 JDK 21，回合和工具改用虚拟线程。
