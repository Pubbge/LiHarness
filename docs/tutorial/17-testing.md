# 17 测试与收尾

## 本章目标

功能都写完了。这一章做三件事：

1. 把测试补上，理解这个项目**怎么测试**：哪些东西用单元测试、哪些用端到端测试、怎么在不联网的情况下测试模型调用。
2. 对照参考答案做一次全面检查，确认你的代码和它一致。
3. 回顾整体架构，列出可以继续做的方向。

## 测试策略

这个项目的结构让测试变得很容易，因为前面一直坚持的几个设计：

| 设计 | 带来的可测试性 |
|---|---|
| 内核不依赖 Spring（[第 05 章](05-plugin-kernel.md)） | `Harness.builder().home(临时目录).workspace(临时目录).plugins(...).start()`，几毫秒就能起一个完整的内核，不需要启动 Web 服务器 |
| 会话存储是可替换的服务（[第 07 章](07-sessions.md)） | 测试用内存存储，或者测试里写一个最简单的 `List` 存储 |
| Mock 模型（第 [03](03-model-interface.md)、[08](08-tools.md) 章） | 不联网、结果确定，按关键词调用工具，能覆盖完整的 Agent Loop |
| 投影是纯函数（第 [07](07-sessions.md)、[08](08-tools.md)、[14](14-compaction.md) 章） | 直接构造事件列表，断言投影出的消息 |
| 外部依赖都是参数（`Clock`、`Function<String,String> environment`） | 测试时传固定的时钟、假的环境变量 |
| 回合结果是一个 `CompletableFuture`（[第 07 章](07-sessions.md)） | `turns().start(...).outcome().get()` 同步等待回合结束 |

测试分三层：

```mermaid
flowchart TB
    U["单元测试<br/>MessageProjection、SettingsFile、ToolPipeline"]
    K["内核测试<br/>PluginHost、TurnRunner：用测试专用的小插件"]
    E["端到端测试<br/>HarnessScenariosTest：全部内置插件 + Mock 模型"]
    P["协议测试<br/>OpenAiChatModelTest：本地假服务器"]
    U --> K --> E
    P
```

## 跟着写

把参考答案（`dev-testing-1203` 分支）的两个测试目录取出来：

```bash
git checkout dev-testing-1203 -- backend/liharness-runtime/src/test backend/liharness-plugins/src/test
```

`backend/liharness-plugins/pom.xml` 加上对 runtime 的**测试范围**依赖（端到端测试需要真实的内核来装载插件，但生产代码依然只依赖 api）：

```diff
--- a/backend/liharness-plugins/pom.xml
+++ b/backend/liharness-plugins/pom.xml
@@ -32,6 +32,12 @@
             <groupId>org.yaml</groupId>
             <artifactId>snakeyaml</artifactId>
         </dependency>
+        <!-- 只在测试中使用：端到端测试需要真实的内核来装载插件 -->
+        <dependency>
+            <groupId>com.pubbge.liharness</groupId>
+            <artifactId>liharness-runtime</artifactId>
+            <scope>test</scope>
+        </dependency>
         <dependency>
             <groupId>org.junit.jupiter</groupId>
             <artifactId>junit-jupiter</artifactId>
```

### runtime 的测试

| 测试 | 覆盖 |
|---|---|
| `kernel/PluginHostTest` | 依赖出现后启动、依赖消失前先停用依赖方、还有别的提供者时不受影响、`apply` 失败时回滚、只重新应用配置变化的插件、尊重停用列表、按启动逆序关闭 |
| `agent/TurnRunnerTest` | 整个回合记入会话、输入守卫、同一会话的第二个回合被拒绝、取消、缺少依赖时拒绝启动、委派进入子会话 |
| `session/MessageProjectionTest` | 工具调用与结果配对、补上"未执行"、压缩、清空 |
| `tool/ToolPipelineTest` | 参数解析、未知工具、过滤器、错误参数、拦截器顺序与短路 |
| `config/SettingsFileTest` | 文件不存在、读写往返、非法 YAML、占位符、绑定到 record |

`session/ListSessionStore` 是测试专用的最简存储：一个 `Map<String, List>`。

读 `PluginHostTest` 是理解插件生命周期最好的方式：每个测试用几个十几行的匿名插件，构造出一种依赖关系，再断言状态。比如"停用提供者之前先停用依赖方"：

```java
// 插件 A 提供服务 X，插件 B 依赖 X
host.disable("a");
// 断言：B 先变成 WAITING，然后 A 才被停用（检查撤销的顺序）
```

### plugins 的测试

**`HarnessScenariosTest`**：用全部内置插件和 Mock 模型，把界面欢迎页上的每个示例问题跑一遍：调用时间工具、计算、记忆、子代理、待办、技能、输入守卫、审批、只读命令、禁用工具、压缩、MCP 演示服务器、重启后会话还在。每个测试都是"问一句话 → 等回合结束 → 检查会话里的事件或观测面板的数据"。

```java
@Test
void callsTimeTool() throws Exception {
    Session session = harness.sessions().create();
    assertEquals(TurnOutcome.COMPLETED, ask(session, "现在几点了？"));
    assertTrue(toolsCalled(session).contains("get_time"));
}
```

这是最有价值的一组测试：它从用户的角度验证了每一项功能，任何一章的改动破坏了别的功能，这里都会失败。

**`OpenAiChatModelTest`**：用 JDK 自带的 `com.sun.net.httpserver.HttpServer` 在本机起一个假的模型服务，返回预先写好的 SSE 响应，验证流式解析、工具调用片段的拼接、错误分类、取消。不依赖任何 mock 框架。

### 运行

```bash
./mvnw test
```

只跑某一个测试类：

```bash
./mvnw -pl backend/liharness-runtime test -Dtest=PluginHostTest
./mvnw -pl backend/liharness-plugins -am test -Dtest=HarnessScenariosTest -Dsurefire.failIfNoSpecifiedTests=false
```

前端的测试：

```bash
cd desktop && npm test
```

前端的 `state/transcript.test.ts`、`state/trace.test.ts` 用事件列表测试"事件 → 界面"的投影，和后端的 `MessageProjectionTest` 是同一种思路。

## 对照参考答案

参考答案就是 `dev-testing-1203` 分支。在你自己的分支上，于仓库根目录执行：

```bash
git diff dev-testing-1203 --stat -- backend desktop/src pom.xml
```

应该没有输出（不考虑空白和你自己的写法差异）。如果有不同，要么是你的写法和参考答案不一样（只要测试通过就没问题），要么是漏了什么，可以回到对应的章节查看。

## 回顾

```mermaid
flowchart TB
    subgraph desktop["desktop"]
        Rust["Rust 进程管家"]
        UI["React：事件 → 界面"]
    end
    subgraph server["liharness-server（Spring）"]
        HTTP["REST + SSE"]
    end
    subgraph runtime["liharness-runtime（内核）"]
        Host["PluginHost<br/>扩展点 · 服务 · 事件总线"]
        Core["内核服务<br/>Sessions · ModelCatalog · ToolInvoker<br/>SystemPromptAssembler · Credentials"]
        Turn["TurnRunner"]
    end
    subgraph plugins["liharness-plugins"]
        P["模型：openai · mock<br/>Agent：agent-loop · subagent<br/>工具：time · calculator · weather · filesystem · shell · web · memory · todo · mcp<br/>护栏：guardrails<br/>提示词：base-prompt · skills<br/>存储：jsonl-store<br/>上下文：compaction"]
    end
    api["liharness-api（契约）"]
    Rust --> HTTP
    UI --> HTTP
    HTTP --> runtime
    runtime --> api
    plugins --> api
```

贯穿全部章节的几个思想：

1. **事件溯源**：会话是只追加的事件日志，模型消息、界面、存储、记忆、待办、技能激活、压缩都是它的投影。
2. **微内核 + 插件**：内核只负责连接，能力都是插件；插件通过扩展点贡献能力、通过服务协作，停用时自动撤销。
3. **确定性的边界**：工作区沙箱、护栏、审批都由程序保证，不依赖模型自觉。
4. **给模型用的接口要为模型设计**：错误信息能指导下一步，输出有上限，参数解析宽容。
5. **先跑起来，再重构**：每一次抽象都是在问题真正出现时才引入的。

## 可以继续做的

- **外部插件**：从 jar 文件加载插件（独立的类加载器、清单、版本检查），在设置页安装和卸载。`Plugin` 接口要求无参构造器，就是为此准备的。
- **按 token 而不是消息数触发压缩**：用每个模型的上下文窗口，结合 `ModelCalled` 里的上下文构成。
- **每个会话单独选择模型**。
- **自动重试**：`ChatException.Kind.retryable()` 已经有了，可以写一个包装 `ChatModel` 的装饰器，按指数退避重试。
- **`web_fetch` 防 SSRF**（[第 10 章](10-files-and-web.md)思考题）、**JSONL 半行修复**（[第 09 章](09-jsonl-store.md)思考题）、**命令白名单的绕过**（[第 11 章](11-guardrails.md)思考题）。
- **接入其他协议的模型服务**（Anthropic、Gemini），或者把 Spring AI 包装成一个模型服务商。
- **接入外部编排框架**（如 Google ADK）：写一个适配用的 `Agent` 实现。
- **打包发布**：用 jlink 生成精简的 JRE，和 jar 一起放进 Tauri 的安装包。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[16 MCP：接入外部工具](16-mcp.md)
<!-- nav:end -->
