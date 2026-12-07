<div align="center">

# LiHarness

**一切皆插件的桌面 AI Agent Harness**

Java 插件内核 · Tauri 2 原生外壳 · React 本地控制台

[![Version](https://img.shields.io/badge/version-0.1.0-orange)](CHANGELOG.md)
[![Java](https://img.shields.io/badge/Java-17-007396?logo=openjdk)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.1-6DB33F?logo=springboot)](https://spring.io/projects/spring-boot)
[![Tauri](https://img.shields.io/badge/desktop-Tauri%202-24c8db?logo=tauri)](https://v2.tauri.app/)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

[这是什么](#这是什么) · [功能](#功能) · [快速开始](#快速开始) · [完整启动教程](#完整启动教程) · [架构](#架构) · [从零实现教程](docs/tutorial/README.md) · [文档](docs/README.md)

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
| 技能 | `SKILL.md` 说明书按需注入，清单常驻、全文按需；设置页上传 `.md` 或技能文件夹的 `.zip`，附带的脚本、参考资料一并安装 |
| Camera 问题分析 | 切到 camera Agent，上传 logcat / dmesg / tombstone / bugreport.zip：代码把日志解析成 camera 领域模型，检测器按 sensor、MIPI 接收、无帧、ISP/SMMU、crash、请求与 buffer 定位根因，模型在此基础上推理，证据由代码逐条核对。见 [docs/camera.md](docs/camera.md) |
| 附件 | 输入框点回形针、拖入或粘贴文件：文本类文件（代码、日志、CSV、JSON……）内容直接给模型，图片发给勾选了"能看图"的模型，其他文件给出路径让模型用工具处理 |
| 多 Agent | 用一个 md 文件定义角色；`subagent` 工具把子任务委派给子会话 |
| MCP | 接入本机命令启动的服务器（stdio）和远程服务器（Streamable HTTP、旧版 SSE，可带认证请求头）；设置页里点一下就能连上常用服务器（文件系统、记忆、网页抓取、Git……），它的工具和内置工具走同一条管线 |
| 可观测 | "轨迹"视图：统计数字、执行时间线、时序图、按回合分组的步骤明细；上下文用量；一键导出会话日志 |

## 快速开始

已经装好 JDK 17、Node.js 20+、Rust 和 Tauri 系统依赖的话，三步就能跑起来：

```bash
git clone https://github.com/Pubbge/LiHarness.git && cd LiHarness
./mvnw -q package -DskipTests            # 构建后端
cd desktop && npm install && npm run tauri dev   # 启动桌面应用，它会自动拉起后端
```

第一次从零开始，请按下面的完整教程来。

想直接做一个双击就能运行、目标机器不用装 Java 的安装包，见[打包成双击即用的应用](#打包成双击即用的应用)。

## 完整启动教程

LiHarness 由两部分组成：**Java 后端**（智能体内核）和 **Tauri 桌面应用**（Rust 外壳 + React 界面）。桌面应用启动时会自动拉起后端，所以平时只需要启动桌面应用；但它启动的是已经打包好的后端 jar，因此要先构建后端。

### 1. 准备环境

| 工具 | 版本 | 用途 |
|---|---|---|
| JDK | 17 | 编译和运行后端（Maven 不用装，仓库自带 `./mvnw`） |
| Node.js | 20 或更新 | 前端构建、Tauri 命令行；MCP 服务器常用的 `npx` 也来自它 |
| Rust | stable | 编译 Tauri 外壳 |
| Tauri 系统依赖 | — | 各平台的 WebView 和编译工具链 |

**macOS**（以 Homebrew 为例）：

```bash
xcode-select --install                    # Xcode 命令行工具（Tauri 编译需要）
brew install --cask temurin@17            # JDK 17
brew install node                         # Node.js
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh   # Rust
```

**Windows**（PowerShell，以 winget 为例）：

```powershell
winget install EclipseAdoptium.Temurin.17.JDK
winget install OpenJS.NodeJS.LTS
winget install Rustlang.Rustup
```

另外还要安装 Microsoft C++ 生成工具（勾选"使用 C++ 的桌面开发"）。WebView2 在 Windows 10/11 上通常已经自带。

**Linux**（Debian / Ubuntu）：

```bash
sudo apt update
sudo apt install openjdk-17-jdk build-essential curl wget file \
  libwebkit2gtk-4.1-dev libxdo-dev libssl-dev libayatana-appindicator3-dev librsvg2-dev
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh
# Node.js 建议用 nvm 或 fnm 安装 20 以上的版本
```

其他发行版的 Tauri 依赖见 [Tauri 前置条件](https://v2.tauri.app/start/prerequisites/)。

装完后**重新打开终端**，确认版本：

```bash
java -version      # 17.x
node --version     # v20 或更新
rustc --version    # 有输出即可
```

`java -version` 不是 17 的话，说明装了多个 JDK，把 `JAVA_HOME` 指向 JDK 17（macOS 上可以用 `export JAVA_HOME=$(/usr/libexec/java_home -v 17)`）。

### 2. 获取代码

```bash
git clone https://github.com/Pubbge/LiHarness.git
cd LiHarness
```

### 3. 构建后端

在仓库根目录执行（Windows 上把 `./mvnw` 换成 `mvnw.cmd`）：

```bash
./mvnw -q package -DskipTests
```

第一次会下载 Maven 和依赖，需要几分钟。完成后会生成 `backend/liharness-server/target/liharness-server.jar`，桌面应用就是启动它。

### 4. 启动桌面应用

```bash
cd desktop
npm install          # 只有第一次和依赖变化时需要
npm run tauri dev
```

第一次会编译 Rust，需要几分钟。之后会依次发生：

1. Vite 在 `http://localhost:1420` 启动前端开发服务器；
2. 窗口打开，显示"正在启动后端…"；
3. Rust 外壳生成随机端口和令牌，执行 `java -jar liharness-server.jar` 拉起后端，等它的健康检查通过（最多 60 秒）；
4. 进入聊天界面。

关掉窗口时，后端会跟着退出，不会留下 Java 进程。

> **请从终端启动应用。** 这样后端能继承终端的 `PATH`，找到 `npx`、`uvx`、`python3` 等命令，接入 MCP 服务器时要用到。

### 5. 配置模型

不做任何配置也能对话：默认是**不联网的 Mock 模型**，用来体验完整流程。换成真实模型：

1. 点左下角的**设置 → 模型**；
2. 编辑预置的服务商（如 DeepSeek、GLM）填上 API Key 并保存，或者点"添加模型提供商"，填写任意 OpenAI 兼容服务的地址、Key 和模型名；
3. 回到对话，在输入框旁边的模型选择器里选这个服务商的模型；
4. 在模型选择器的菜单里点"测试当前模型的连接"，确认能通。

Key 保存在数据目录的 `.credentials.yaml` 里（权限 600），不会写进 `settings.yaml`。也可以不在界面里填，而是在启动前设置环境变量，比如 `export DEEPSEEK_API_KEY=sk-...`。

### 6. 试一试

- 点欢迎页上的示例问题，比如"帮我算一下 (12+8)*3"、"北京天气怎么样？"，会看到工具卡片；
- 点右上角的**轨迹**，查看这次回答的统计数字、执行时间线和每一步的明细；
- 试试"帮我执行 rm -rf /"，会被护栏拦截；执行只读白名单以外的命令时，会弹出审批卡片等你批准。

### 7. 接入 MCP 服务器（可选）

**设置 → MCP 服务器**，点一个常用服务器的卡片，填好参数后点"连接"：

| 服务器 | 需要 |
|---|---|
| 演示服务器 | `python3` |
| 文件系统、知识图谱记忆、顺序思考、MCP 测试服务器 | Node.js（`npx`） |
| 网页抓取、Git | [uv](https://docs.astral.sh/uv/)（`uvx`） |

首次连接需要下载服务器的包，可能要几十秒。连上以后，卡片上会列出它提供的工具（名字以 `mcp__` 开头），对话里就能直接用了。也可以选"本地命令（stdio）"，填写任意 MCP 服务器的启动命令和环境变量。

**远程服务器**：选"远程服务器（HTTP）"，填地址和请求头（例如 `Authorization: Bearer <令牌>`）。新服务器一般用 Streamable HTTP，地址通常以 `/mcp` 结尾；只提供 `/sse` 地址的老服务器选"SSE（旧版）"。请求头和环境变量的值都存进凭据文件，`settings.yaml` 里只留占位符。也可以直接写配置：

```yaml
plugins:
  mcp:
    servers:
      - id: docs
        type: http                      # stdio（默认）、http、sse
        url: https://example.com/mcp
        headers:
          Authorization: ${credential:mcp.docs.header.Authorization}
```

远程服务器重启后，在 MCP 页面点"全部重新连接"即可。

### 8. 只启动后端（调试用）

调试后端时，可以不开桌面应用，用 `dev` 模式单独运行：端口固定为 8765，令牌固定为 `dev-token`，数据放在 `~/.liharness-dev`，和桌面应用的数据互不影响。

```bash
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev

# 另开一个终端
curl -H "Authorization: Bearer dev-token" http://127.0.0.1:8765/api/health   # {"status":"UP"}
curl http://127.0.0.1:8765/api/health                                         # 没带令牌：被拒绝
```

在 IntelliJ IDEA 里调试：打开根目录的 `pom.xml` 导入工程，运行 `com.pubbge.liharness.server.LiHarnessServer`，在 Program arguments 里填 `--spring.profiles.active=dev`。

### 9. 改了代码之后

| 改了什么 | 怎么生效 |
|---|---|
| 前端（`desktop/src`） | 保存后自动热更新 |
| 后端（`backend`） | 重新执行 `./mvnw -q package -DskipTests`，再重启 `npm run tauri dev` |
| Rust 外壳（`desktop/src-tauri`） | `npm run tauri dev` 会自动重新编译并重启 |

### 10. 运行测试

```bash
./mvnw test              # 后端：内核单元测试 + 用全部内置插件跑的端到端场景测试
cd desktop && npm test   # 前端
```

端到端测试里有一项会启动 MCP 演示服务器，需要本机有 `python3`。

### 11. 数据放在哪里

| 启动方式 | 数据目录 |
|---|---|
| 桌面应用 | macOS：`~/Library/Application Support/com.pubbge.liharness`<br/>Windows：`%APPDATA%\com.pubbge.liharness`<br/>Linux：`~/.local/share/com.pubbge.liharness` |
| `--spring.profiles.active=dev` | `~/.liharness-dev` |

目录里的内容：

```
settings.yaml          默认模型、停用的插件、每个插件的配置
.credentials.yaml      API Key 等密钥
plugins/<插件 id>/     各插件的数据：会话文件、技能、角色文件……
logs/backend.log       后端日志（桌面应用启动时）
runtime/backend.json   后端进程的运行记录（不含令牌）
```

### 12. 常见问题

| 现象 | 原因与解决 |
|---|---|
| 窗口一直显示"正在启动后端…"，最后提示失败 | 先看数据目录下的 `logs/backend.log`。最常见的是没有先构建后端 jar，或者 `java` 不是 17。可以用环境变量 `LIHARNESS_JAVA` 指定 java 的完整路径，`LIHARNESS_JAR` 指定 jar 的位置 |
| `./mvnw: Permission denied` | 执行 `chmod +x mvnw` |
| `npm run tauri dev` 报 1420 端口被占用 | 有别的 Vite 进程在跑，关掉它再试 |
| 改了后端代码没有生效 | 桌面应用启动的是打包好的 jar，要重新构建后端并重启应用 |
| MCP 服务器提示找不到命令 | 没装 Node.js 或 uv，或者应用不是从终端启动的，后端的 `PATH` 里找不到 `npx` / `uvx` |
| 测试模型连接失败 | 检查地址（填到 `/v1` 这一级即可，`/chat/completions` 会自动补上）、Key 和模型名；公司网络下可能需要代理 |
| macOS 编译 Rust 报找不到 `cc` / `xcrun` | 没装 Xcode 命令行工具，执行 `xcode-select --install` |
| Windows 编译 Rust 报 `link.exe not found` | 没装 C++ 生成工具 |

## 打包成双击即用的应用

上面的教程面向开发。要装到自己电脑的"应用程序"里，或者发给最终用户，执行一次：

```bash
cd desktop
npm install          # 只有第一次需要
npm run package
```

`npm run package` 会依次做三件事：

1. 用 `./mvnw package -DskipTests` 构建后端 jar；
2. 用 `jlink` 生成一个约 50 MB 的精简 JRE（只包含后端实际用到的 JDK 模块）；
3. 把 jar 和 JRE 放进 Tauri 安装包，再编译桌面外壳。

产物都在仓库根目录的 `dist/` 下：

| 平台 | 文件 | 怎么用 |
|---|---|---|
| macOS | `LiHarness-<版本>-macos-<arm64 或 x64>.zip` | 解压得到 `LiHarness.app`，双击运行（可以拖进"应用程序"） |
| Windows | `LiHarness-<版本>-windows-x64-portable.zip` | **免安装版**：解压到任意文件夹，双击 `LiHarness.exe` |
| Windows | `LiHarness_<版本>_x64-setup.exe` | 安装程序，装好后从开始菜单打开 |
| Linux | `desktop/src-tauri/target/release/bundle/deb/`、`.../appimage/` | 安装包 |

Windows 免安装版解压后长这样，`resources` 文件夹要和 exe 放在一起：

```
LiHarness/
├── LiHarness.exe
└── resources/
    ├── liharness-server.jar
    └── runtime/          精简 JRE
```

### 用 GitHub Actions 一次打出全部平台

Windows 版只能在 Windows 上打包，Intel Mac 版只能在 Intel Mac 上打包（jlink 生成的 JRE 跟系统和 CPU 架构绑定）。手边没有这些机器时，用仓库里的 [`.github/workflows/release.yml`](.github/workflows/release.yml)：

- 在 GitHub 的 **Actions → Release → Run workflow** 手动运行，构建完成后在这次运行的页面底部下载 `LiHarness-windows-x64`、`LiHarness-macos-arm64`、`LiHarness-macos-x64` 三个压缩包；
- 或者推送一个 `v` 开头的 tag（如 `git tag v0.1.0 && git push origin v0.1.0`），构建完成后自动创建 GitHub Release，附上全部文件。

macOS 默认只构建 `.app` 并压缩成 zip，不依赖 `hdiutil`（它在没有图形会话的环境里容易失败）。需要 `.dmg` 时执行：

```bash
npm run package:installer
```

安装包自带 JRE 和后端 jar，**目标机器不需要安装 Java、Node.js 或 Rust**，双击 `LiHarness.app` 或安装包即可运行。数据目录和不打包时一样。

几个注意点：

- **必须在目标平台上构建**：macOS 上打出的是 `.app` / `.dmg`，Windows 上打出免安装 zip 和 `.exe` 安装程序，Linux 上打出 `.deb` / `.AppImage`。Tauri 和 jlink 都不做跨平台编译，没有对应机器就用上面的 GitHub Actions。
- **Windows 需要 WebView2**：Windows 11 和更新过的 Windows 10 都自带；极少数精简系统没有时，安装程序会自动下载，免安装版则需要先装 [WebView2 运行时](https://developer.microsoft.com/microsoft-edge/webview2/)。
- **MCP 服务器仍可能需要本机命令**：演示服务器要 `python3`，`npx` 类服务器要 Node.js，`uvx` 类要 uv。不接 MCP 的话，对话和内置工具都不需要这些。
- **macOS 使用 ad-hoc 签名**：`tauri.conf.json` 里设置了 `signingIdentity: "-"`，本机构建的应用可以直接打开；复制到别的 Mac 或从网上下载时，Gatekeeper 仍可能提示"无法验证开发者"。右键 → 打开，或执行 `xattr -dr com.apple.quarantine /Applications/LiHarness.app`。正式分发需要把 `signingIdentity` 换成 Apple Developer 证书，打开 hardened runtime，并给 JVM 加上 `allow-jit` 等 entitlements 后公证。
- **Windows 未签名**：SmartScreen 可能提示"Windows 已保护你的电脑"，点"更多信息 → 仍要运行"；正式分发需要代码签名证书。
- **排障仍可覆盖**：`LIHARNESS_JAVA` / `LIHARNESS_JAR` 环境变量优先级最高，可以临时指定别的 java 或 jar；后端日志 `logs/backend.log` 里会记录本次实际使用的路径。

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
| [快速熟悉手册](docs/quickstart.md) | 30 分钟建立对代码的整体印象：心智模型、一个回合的生命周期、文件地图 |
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
