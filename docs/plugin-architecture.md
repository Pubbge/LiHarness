# 插件架构

> LiHarness 的内核只负责"装载插件、记账、调度"。模型服务商、工具、护栏、会话存储、系统提示词、Agent，全都是插件。本文讲清楚插件机制的几个概念、它们怎么配合，以及怎么写一个插件。

背景见 [ADR-0013：一切皆插件](adr/0013-everything-is-a-plugin.md)。代码在 `liharness-api` 的 `kernel` 包（契约）和 `liharness-runtime` 的 `kernel` 包（实现）。

## 1. 四个概念

| 概念 | 是什么 | 类比 Android |
|---|---|---|
| **插件** `Plugin` | 一个可以在运行时启用、停用的能力单元，有全局唯一的 id | 一个 APK |
| **扩展点** `ExtensionPoint<T>` | 一种可以同时挂多个实现的插槽，读取方看到所有插件挂上去的东西 | 一类组件（Activity、Service……） |
| **扩展** `Extension` | 插件挂在扩展点上的具体对象，同一个扩展点内名字唯一 | APK 声明的某个组件 |
| **服务** | 同一时刻只有一个生效的单例，按类型查找，插件可以声明依赖它 | 按名字注册的系统服务 |

扩展点和服务的区别是最需要分清的：**可以有零到多个、并列生效的，用扩展点；必须有、且只能有一个的，用服务。** 只有服务参与依赖计算。

内核定义的扩展点（`ExtensionPoints`）：

| 扩展点 | 扩展的类型 | 谁在读 |
|---|---|---|
| `MODEL_PROVIDER` | `ModelProvider`：一家模型服务商 | `ModelCatalog` |
| `TOOL` | `Tool`：一个可供模型调用的工具 | 工具管线 `ToolInvoker` |
| `TOOL_INTERCEPTOR` | `ToolInterceptor`：工具执行前的检查，可以放行、改写或拦截 | 工具管线 |
| `PROMPT_SECTION` | `PromptSection`：系统提示词的一个段落 | `SystemPromptAssembler` |
| `CONTENT_GUARD` | `ContentGuard`：检查用户输入和模型输出 | 回合执行 |
| `INSPECTOR` | `Inspector`：给界面观测面板提供数据 | `GET /api/state` |
| `AGENT` | `Agent`：怎么跑一个回合 | `TurnRunner` |

服务：内核提供 `Sessions`、`ModelCatalog`、`ToolInvoker`、`SystemPromptAssembler`、`Credentials`；插件提供 `SessionStore`（会话存在哪里，由 `jsonl-store` 提供）和 `ToolApprovals`（人工审批，由 `guardrails` 提供）。同一类型的服务可以有多个提供者，后提供的生效，撤销后回退到之前的。

## 2. 插件只做一件事：`apply`

```java
public interface Plugin {
    String id();                                     // 全局唯一，也是 settings.yaml 中 plugins 下的配置键
    default String description() { ... }            // 给界面看的一句话
    default Set<Class<?>> requires() { return Set.of(); }   // 依赖的服务
    void apply(PluginContext context) throws Exception;     // 启用时调用
}
```

内核调用 `apply` 时交给插件一个 `PluginContext`，这是插件和内核之间唯一的通道：

| 方法 | 作用 |
|---|---|
| `register(point, extension)` | 往扩展点上挂一个扩展 |
| `extensions(point)` | 读取某个扩展点的实时视图（包括别的插件挂的） |
| `provide(type, service)` | 提供一个服务 |
| `service(type)` | 取一个在 `requires()` 里声明过的服务 |
| `on(eventType, listener)` | 订阅内核事件 |
| `onDispose(cleanup)` | 登记停用时要做的清理，比如关闭线程、结束子进程 |
| `config()` | 本插件的配置，即 `settings.yaml` 中 `plugins.<id>` 这一节，可以绑定到 record |
| `dataDirectory()` | 本插件专属的数据目录 `<数据目录>/plugins/<id>/` |

## 3. 停用时自动撤销：作用域

每次 `register`、`provide`、`on`、`onDispose` 都会产生一张"撤销凭证"（`Registration`）。插件拿到的 `PluginContext` 是内核专门为它创建的，里面绑定着这个插件自己的**作用域**（`PluginScope`），凭证会被自动收进作用域。

```mermaid
flowchart TB
    subgraph host["PluginHost"]
        subgraph e1["openai 的档案"]
            C1["专属 PluginContext"] --> S1["作用域：[删 GLM 服务商, 关闭 IdleWatch]"]
        end
        subgraph e2["mock 的档案"]
            C2["专属 PluginContext"] --> S2["作用域：[删 Mock 服务商]"]
        end
    end
    Reg["扩展点注册表（全局一个）<br/>MODEL_PROVIDER = [GLM, Mock]"]
    C1 -- register --> Reg
    C2 -- register --> Reg
```

停用插件时，内核关闭它的作用域，按注册的**逆序**撤销全部凭证（后注册的东西可能依赖先注册的）。所以：

- 插件作者不需要写任何反注册的代码；
- 停用一个插件只会撤销它自己注册的东西，不会影响别的插件；
- `apply` 抛异常时，已经注册的部分全部回滚，插件状态变为 `FAILED`，其他插件不受影响。

读是全局的，写是按插件隔离的：任何插件都能看到某个扩展点上的全部扩展，但只能通过自己的 context 注册，撤销也只能撤销自己的。插件只依赖 `liharness-api`，拿不到注册表本身，也拿不到别人的凭证。

## 4. 依赖与生命周期

插件在 `requires()` 里声明依赖的服务。内核保证：**依赖的服务全部可用时才调用 `apply`**；运行中依赖消失，插件被自动停用；依赖恢复，再自动启用。插件的安装顺序因此不重要。

```mermaid
stateDiagram-v2
    [*] --> WAITING: 安装
    WAITING --> ACTIVE: 依赖都在，apply 成功
    WAITING --> FAILED: apply 抛异常（已注册的全部回滚）
    ACTIVE --> WAITING: 依赖的服务消失
    ACTIVE --> DISABLED: 用户停用
    FAILED --> WAITING: 用户重新启用
    DISABLED --> WAITING: 用户启用
```

一个真实的例子：`shell` 插件提供执行命令的工具，它在 `requires()` 里声明 `ToolApprovals`。审批服务由 `guardrails` 插件提供。于是"能执行命令、却没有人审批"的情况不会出现：`guardrails` 没启动时 `shell` 不会启动，`guardrails` 被停用时 `shell` 先被停用。

`PluginHost` 用一个"调和"循环实现这一点：每当服务出现或消失，就把依赖已不满足的插件停掉、把依赖已满足的插件启动，直到没有变化为止。用户停用的插件记在 `settings.yaml` 的 `disabledPlugins` 里，重启后依然停用。配置变化时，只有配置发生变化的插件会被重新应用（先撤销，再 `apply`）。

## 5. 写一个插件

以内置的 `time` 插件为例，它往 `TOOL` 扩展点上挂一个工具：

```java
public final class TimePlugin implements Plugin {

    @Override
    public String id() {
        return "time";
    }

    @Override
    public String description() {
        return "让模型查询当前时间";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new CurrentTimeTool(Clock.systemDefaultZone()));
    }
}
```

工具实现 `Tool`：名字、给模型看的说明、参数的 JSON Schema、执行逻辑。出错时返回 `ToolResult.error(...)`，错误会作为工具结果交给模型，让它自己修正，而不是中断回合。

```java
final class CurrentTimeTool implements Tool {

    public String name() { return "get_time"; }

    public String description() {
        return "获取当前日期和时间。用户问到现在几点、今天几号、星期几、时间间隔时使用。";
    }

    public String parameters() {
        return """
            {"type":"object","properties":{"timezone":{"type":"string","description":"IANA 时区名"}}}""";
    }

    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        ...
        return ToolResult.ok("2026-12-03 21:00:00 星期四（Asia/Singapore）");
    }
}
```

然后把插件加进 `BuiltinPlugins.all()`。`ToolContext` 里还能拿到当前会话、工作区、取消令牌，以及向界面报告进度（`progress`）、把子任务委派给另一个 Agent（`delegate`）。

更多场景（加一个模型服务商、加一个提示词段落、加一个观测面板、提供服务）见 [开发者指南第 13 节](developer-guide.md#13-扩展指南按场景)。

## 6. 现在的限制

- **只有内置插件。** 插件都在 `BuiltinPlugins` 里随应用发布。`Plugin` 要求无参构造器是为外部 jar 预留的，但独立类加载器、插件清单、版本检查、插件市场都还没有实现。
- **扩展名没有命名空间。** 同一个扩展点里名字不能重复，先注册的生效，后注册的插件启动失败。支持第三方插件时，需要按"插件 id + 扩展名"做命名空间。
- **插件都是可信的。** 插件和内核在同一个 JVM 里，能读到所有扩展点，也能用反射绕过访问限制。加载不可信的第三方插件之前，需要权限声明和隔离。

这些都在 [路线图](roadmap.md) 里。
