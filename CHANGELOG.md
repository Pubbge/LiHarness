# 更新日志

本文件记录项目的重要变更，格式遵循 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [Unreleased]

### Changed
- **界面改版**：去掉右侧常驻的观测面板，顶栏加上"对话 / 轨迹"切换和会话日志导出。轨迹视图集中展示统计数字、执行时间线（输入 / 模型 / 工具）、最近一个回合的时序图、按回合分组的步骤明细，以及上下文、记忆、待办、压缩的状态。
- 输入框加上上下文用量圆环；回答去掉头像。
- **设置页补全**：MCP 服务器、工具与权限、技能、插件（可启停）都换成了真正的页面，去掉"待实现"的占位。

### Added
- **Camera 逻辑链与代码佐证**：报告的结论改为“分析过程”——从排除其他环节到定位问题的编号步骤，每步标出日志事实 / 代码 / 推断，并贴出日志原文和源码原文；代码逐条核对每一步的日志行和源码行，第一根因的链条不完整时打回重做。新增源码目录配置（`plugins.camera.sourceDirectories`）和 `camera_code_search`、`camera_code_read` 工具；检测器结论自动生成参考逻辑链；新增应用与显示侧检测（Surface 失效、BufferQueue 被 abandon、渲染失败丢帧，平台无错误时判为根因）。
- **Camera HTML 报告**：camera Agent 每次分析另存一份独立的 HTML 报告，结论、根因、检测器结论、crash 下面都贴出被引用日志行的前后原文（高亮被引用的行，可展开更大上下文），没有证据的观点明确标出。对话里的链接可以直接用系统浏览器打开。
- **Camera 案例库**：查清根因的 bug 在设置页用 analysis_id 存成案例（特征由代码生成、结论由人确认），以后的分析自动比对并列出相似历史案例。四项加权匹配（信号、首要错误、关键字段、关键日志），附留一法评测。案例目录可配置成共用 git 仓库，带日志摘录的案例可直接当评测题。
- **Camera 问题分析**：新增 `camera` 插件。日志（logcat、dmesg、tombstone、bugreport.zip）解析成 camera 领域模型；6 个检测器覆盖 sensor 上电/probe、CSIPHY/CSID 接收错误、SOF freeze、IFE 总线与 SMMU、native crash、请求超时与 buffer 耗尽；`Diagnoser` 区分根因和现象。`camera` Agent 用代码固定排查流程，交给 `camera-analyst` 推理后逐条核对证据。输入框新增 Agent 选择。新增评测集格式、打分器和 13 道样例题（`eval/camera`）。
- agent-loop 插件提供 `AgentLoopFactory` 服务，其他插件可以用代码定义角色。
- **MCP 远程服务器**：除了本机命令（stdio），还能接 Streamable HTTP 和旧版 HTTP + SSE 服务器，支持认证请求头（值存进凭据文件）；设置页新增"远程服务器（HTTP）"表单和"全部重新连接"按钮。传输层抽成 `McpTransport`，客户端会回应服务器发来的 `ping`。
- **上传技能**：设置 → 技能里点击或拖入 `SKILL.md`、`名字.md`，或技能文件夹打包的 `.zip`（一个包里可以有多个技能），同名替换、立即生效，也可以删除。技能目录里的脚本、参考资料会在技能激活时列给模型。
- **聊天附件**：输入框可以点回形针、拖入或粘贴文件，单个最大 300 MB（够放 bugreport.zip）。文本类文件内容直接附给模型（过长截断），图片发给服务商里勾选了"能看图"的模型，其他文件给出本机路径让模型用工具处理；可以只发附件不写文字。
- **Windows 免安装版与三平台 CI**：`npm run package` 在 Windows 上额外产出解压即用的 `windows-x64-portable.zip`（`LiHarness.exe` + `resources/`）和 NSIS 安装程序；新增 `.github/workflows/release.yml`，在 Windows、Apple Silicon Mac、Intel Mac 上分别打包，推送 `v*` tag 时自动发布 Release。
- **自带运行时的安装包**：`npm run package` 用 `jlink` 生成精简 JRE，和后端 jar 一起打进 Tauri 安装包；目标机器不需要安装 Java。新增 `desktop/scripts/prepare-bundle.mjs`，Rust 外壳优先使用安装包内的运行时，开发模式仍回退到系统 JDK。
- MCP 常用服务器预设：文件系统、知识图谱记忆、顺序思考、网页抓取、Git、官方测试服务器、附带的演示服务器，以及自定义命令。
- MCP 接口支持参数和环境变量；环境变量的值保存在凭据文件里，删除服务器时一并清除；参数开头的 `~` 展开为用户主目录。

### Fixed
- 演示 MCP 服务器的脚本路径带空格时（如 macOS 的 `Application Support`）被拆成多个参数，导致连接失败。
- MCP 服务器的启动超时从 20 秒放宽到 60 秒，`npx`、`uvx` 首次运行需要下载。

## [0.1.0] - 2026-12-03

第一个可用版本。后端按"一切皆插件"重写（[ADR-0013](docs/adr/0013-everything-is-a-plugin.md)），并按 17 章教程逐章实现（[ADR-0018](docs/adr/0018-rewrite-and-chapter-delivery.md)）。

### Added
- **插件内核**：插件、扩展点、服务、作用域；插件可在运行时启停，停用时自动撤销全部注册；按服务依赖自动启停。
- **四个后端模块**：`liharness-api`（契约，只依赖 JDK）、`liharness-runtime`（内核）、`liharness-plugins`（内置插件）、`liharness-server`（Spring Boot）。
- **模型**：OpenAI 兼容服务的流式调用、思考过程、推理强度；不联网的 Mock 模型；取消令牌、错误分类、空闲超时。
- **配置**：`settings.yaml` 按插件分节、`.credentials.yaml` 单独存放密钥；设置页管理模型服务商、测试连接；按服务商分组的模型选择器。
- **会话**：只追加的事件日志，JSONL 文件持久化；多会话、重命名、清空；SSE 订阅按序号续传。
- **Agent**：Agent 作为扩展点；"调用模型 → 执行工具"的循环；角色文件定义 Agent；子代理委派。
- **工具**：时间、计算器、天气（演示）、文件读写 / 编辑 / 查找 / 搜索、执行命令、抓取网页；工作区边界。
- **护栏**：输入输出守卫、敏感词、禁用工具；只读白名单外的命令需要人工审批。
- **上下文**：系统提示词段落、跨轮记忆、待办清单、技能（`SKILL.md`）、对话过长时自动压缩。
- **MCP**：通过 stdio 接入 MCP 服务器，附带一个演示服务器。
- **前端**：完整版控制台：会话列表、对话、工具卡片、审批卡片、执行时序图、各插件的观测面板。
- **测试**：内核（插件宿主、回合、工具管线、消息投影、配置文件）的单元测试，以及用全部内置插件和 Mock 模型跑的端到端场景测试。
- **文档**：从零实现教程（第 00–17 章，每章有对应的参考分支）；README、架构总览、插件架构、快速熟悉手册、开发者指南、技术选型、路线图；ADR-0013 至 ADR-0018。

### Changed
- 废弃"固定内核 + 扩展点插件"（ADR-0007）和"分两阶段交付"（ADR-0008），模型接口（ADR-0011）和配置目录（ADR-0012）的决定也被新的 ADR 取代。
- 删除重写前的设计文档、第二阶段需求文档和旧的架构图。

### Known Issues
- 执行命令和 MCP 服务器的子进程会继承后端的环境变量，包括启动令牌 `LIHARNESS_TOKEN`。
- 通过程序写入 `settings.yaml` 时，手写的注释会丢失。
