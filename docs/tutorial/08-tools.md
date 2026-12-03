# 08 工具与 Agent Loop

## 本章目标

让模型能调用工具。模型不知道现在几点、不会精确计算、看不到你电脑上的文件——但它可以说"请帮我调用 `get_time`"，Harness 执行工具，把结果交回模型，模型再基于结果回答。这个"模型 ⇄ 工具"的循环就是 **Agent Loop**，是一切 Agent 的核心。

本章加三个演示工具：`get_time`（当前时间）、`calculator`（四则运算）、`get_weather`（演示天气）。

做完之后：问"现在几点了？"，对话里先出现一张工具卡片 `get_time`（显示参数、结果、耗时），然后是基于结果的回答；右侧时序图画出"Agent → 模型 → Agent → 工具 → Agent → 模型"。Mock 模型也会按关键词调用工具，不用 Key 就能看到完整过程。

## 背景知识：工具调用协议

请求里带上 `tools`，每个工具是一个名字、一段说明和一个参数的 JSON Schema：

```json
{
  "model": "deepseek-chat",
  "messages": [{"role": "user", "content": "现在几点了？"}],
  "tools": [{
    "type": "function",
    "function": {
      "name": "get_time",
      "description": "获取当前日期和时间。用户问到现在几点、今天几号时使用。",
      "parameters": {"type": "object", "properties": {"timezone": {"type": "string"}}}
    }
  }]
}
```

模型决定调用工具时，回复里没有（或很少）正文，而是 `tool_calls`，`finish_reason` 是 `tool_calls`。流式输出时，**工具调用是分段到达的**：

```
data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"get_time","arguments":""}}]}}]}
data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\"time"}}]}}]}
data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"zone\":\"Asia/Shanghai\"}"}}]}}]}
data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}
```

- 第一段带 `id` 和 `name`，参数分好几段到达，要按 `index` 拼起来；
- 一次回复可以有多个工具调用（`index` 0、1、2……）。

Harness 执行工具后，把**模型的这次回复**和**工具结果**都追加到消息里，再调用一次模型：

```json
"messages": [
  {"role": "user", "content": "现在几点了？"},
  {"role": "assistant", "content": null, "tool_calls": [{"id": "call_1", "type": "function",
    "function": {"name": "get_time", "arguments": "{\"timezone\":\"Asia/Shanghai\"}"}}]},
  {"role": "tool", "tool_call_id": "call_1", "content": "2026-12-01 23:12:48 星期二"}
]
```

这里有一个**硬性约束**：每一个 `tool_calls` 里的 id，后面都必须有一条对应 `tool_call_id` 的工具消息，否则服务端直接返回 400。记住这一点，下面的投影规则就是为它设计的。

## 设计

### Agent Loop

```mermaid
flowchart TD
    A["组装请求：消息 + 工具列表"] --> B["调用模型（流式）"]
    B --> C["追加 AssistantMessage"]
    C --> D{"有工具调用？"}
    D -- 否 --> E["结束"]
    D -- 是 --> F["逐个执行工具<br/>追加 ToolCallFinished"]
    F --> G{"达到最大步数？"}
    G -- 否 --> A
    G -- 是 --> H["以 MAX_STEPS 结束"]
```

几个关键决定：

- **每一步都重新从会话日志投影消息。** 不在循环里维护一个 `List<Message>`。工具结果已经追加进日志了，下一步投影自然包含它。Agent 本身没有任何状态。
- **最大步数是保险丝。** 模型可能陷入"调工具 → 不满意 → 再调"的死循环，每一步都花钱。默认 50 步，可以在 `settings.yaml` 的 `plugins.agent-loop.defaultMaxSteps` 修改。达到上限时以 `MAX_STEPS` 结束，提示用户可以说"继续"。
- **工具串行执行。** 一次回复里有多个工具调用时，按顺序一个个执行。并行可以更快，但会让审批（[第 11 章](11-guardrails.md)）、取消、时序图都变复杂；Agent 的耗时主要在模型，不在工具。

### 工具接口

```java
public interface Tool extends Extension {
    String description();   // 给模型看：做什么、什么时候用
    String parameters();    // 参数的 JSON Schema
    ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception;
}
```

- **参数已经解析好了**：`ToolArguments` 提供 `string("city")`、`optionalInteger("limit")` 等方法。工具不需要自己解析 JSON。
- **结果是给模型看的文字**：`ToolResult(output, error)`。
- **`ToolContext`** 提供所在的会话、回合 id、调用 id、取消令牌、进度汇报。

### 工具出错不中断回合

工具找不到、参数不对、执行抛异常……都**不会**让回合失败，而是变成一条错误结果交给模型：

```
没有名为 get_tme 的工具。可用的工具：calculator, get_time, get_weather
参数错误：缺少参数 city
工具执行失败：无法识别的时区：Asia/Beijin，请使用 IANA 时区名，例如 Asia/Shanghai
```

模型看到错误后通常会自己改正再试一次。所以**错误信息要写给模型看**：说清楚错在哪、应该怎么改。唯一会中断回合的是取消。

这些处理集中在内核的 `ToolPipeline` 里，工具作者只需要专注于正常逻辑，必填参数缺了直接让 `arguments.string()` 抛异常就行。

### 投影：保证"有调用必有结果"

回合可能在任何时候结束：执行第一个工具时被用户停止，后端进程被杀……这时日志里有 `AssistantMessage(toolCalls=[A, B])`，却只有 A 的结果，甚至一个都没有。下次投影成消息发给模型，就违反了上面那条硬性约束，这个会话从此每次提问都 400。

所以投影时：遇到带工具调用的助手消息，把它的调用 id 记为"待配对"；遇到 `ToolCallFinished` 就配对；**遇到下一条用户或助手消息、或者日志结束时，还没配对的调用补一条"未执行"的错误结果**。反过来，找不到对应调用的工具结果直接丢弃。这样无论日志怎样中断，投影出的消息都是合法的。

### 工具列表的过滤：`ToolFilter`

`ToolFilter(allowed, denied)`：允许哪些工具、禁止哪些工具。本章所有 Agent 都用 `ToolFilter.ALL`；[第 15 章](15-agents.md)不同角色的 Agent 可以只开放部分工具（比如评审员只能读、不能写）。同一个过滤器既用于"发给模型的工具列表"，也用于"执行前检查"：模型就算编造出一个不在列表里的工具名，也执行不了。

### 新的事件

| | 名字 | 说明 |
|---|---|---|
| 事件 | `ToolCallFinished(callId, toolName, result, duration)` | 工具执行完毕 |
| 实时进度 | `ToolCallStarted(callId, toolName, arguments)` | 工具开始执行，界面上的卡片显示"执行中" |
| 实时进度 | `ToolProgress(callId, message)` | 工具汇报进度 |

"开始执行"为什么不落盘？它只对正在看的人有意义；回合结束后，调用本身已经记在 `AssistantMessage.toolCalls` 里，结果记在 `ToolCallFinished` 里，"开始"这个时刻没有保存的价值。

### Mock 模型会调用工具了

参考答案的 `MockChatModel` 按关键词决定调用哪个工具：问题里有"几点"就调用 `get_time`，有算式就调用 `calculator`，有"天气"就调用 `get_weather`……拿到工具结果后，把结果组织成回答。它只会调用**请求里提供了的**工具：停用了某个工具插件，Mock 也就不会调用它了。这让我们可以不花一分钱、完全确定地观察 Agent Loop 的每一步。

## 跟着写

### 1. `api/llm`：消息与流支持工具调用

#### `Role`、`Message`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/Role.java
package com.pubbge.liharness.llm;

/** 消息的发送方。系统提示词不是消息，单独放在 {@link ChatRequest#systemPrompt()}。 */
public enum Role {
    USER,
    ASSISTANT,
    TOOL
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/Message.java
package com.pubbge.liharness.llm;

import java.util.List;
import java.util.Objects;

/**
 * 对话中的一条消息。三种角色使用的字段不同，请用静态工厂创建。
 *
 * @param toolCalls  仅助手消息使用
 * @param toolCallId 仅工具消息使用，对应 {@link ToolCall#id()}
 * @param error      仅工具消息使用，表示工具执行失败
 */
public record Message(Role role, String text, List<ToolCall> toolCalls, String toolCallId, boolean error) {

    public Message {
        Objects.requireNonNull(role, "role");
        text = text == null ? "" : text;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        if (role == Role.TOOL && toolCallId == null) {
            throw new IllegalArgumentException("工具消息必须带 toolCallId");
        }
        if (role != Role.ASSISTANT && !toolCalls.isEmpty()) {
            throw new IllegalArgumentException("只有助手消息可以带工具调用");
        }
    }

    public static Message user(String text) {
        return new Message(Role.USER, text, List.of(), null, false);
    }

    public static Message assistant(String text, List<ToolCall> toolCalls) {
        return new Message(Role.ASSISTANT, text, toolCalls, null, false);
    }

    public static Message toolResult(String toolCallId, String output, boolean error) {
        return new Message(Role.TOOL, output, List.of(), toolCallId, error);
    }
}
```

三种角色用到的字段不同，用静态工厂创建，紧凑构造器里校验组合是否合法（工具消息必须有 `toolCallId`，只有助手消息能带工具调用）。错误的组合在创建时就失败，而不是等到发给服务端才 400。

#### `ToolSpec`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ToolSpec.java
package com.pubbge.liharness.llm;

import java.util.Objects;

/**
 * 发给模型的工具说明。
 *
 * @param parameters 参数的 JSON Schema
 */
public record ToolSpec(String name, String description, String parameters) {

    public ToolSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(parameters, "parameters");
    }
}
```

发给模型的工具说明，和 `Tool` 接口分开：模型只需要这三样，不需要能执行它的对象。

#### `ChatRequest`

加上 `tools`：

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ChatRequest.java
package com.pubbge.liharness.llm;

import java.util.List;
import java.util.Objects;

/** 一次模型调用的输入。不包含模型名：{@link ChatModel} 实例已经绑定到具体模型。 */
public record ChatRequest(String systemPrompt, List<Message> messages, List<ToolSpec> tools, int maxOutputTokens) {

    public ChatRequest {
        systemPrompt = systemPrompt == null ? "" : systemPrompt;
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        tools = tools == null ? List.of() : List.copyOf(tools);
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens 必须为正数");
        }
    }
}
```

#### `ChatChunk`、`FinishReason`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ChatChunk.java
package com.pubbge.liharness.llm;

/** 响应流中的一个片段。 */
public sealed interface ChatChunk {

    /** 正文的一段。 */
    record TextDelta(String text) implements ChatChunk {
    }

    /** 思考过程的一段，不发回给模型。 */
    record ReasoningDelta(String text) implements ChatChunk {
    }

    /**
     * 工具调用的一段。同一个调用的多个片段按 index 归并：id 和 name 只在第一段出现，arguments 分多段到达。
     */
    record ToolCallDelta(int index, String id, String name, String arguments) implements ChatChunk {
    }

    /** 流的最后一个片段。 */
    record Finished(FinishReason reason, TokenUsage usage) implements ChatChunk {
    }
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/FinishReason.java
package com.pubbge.liharness.llm;

/** 模型停止输出的原因。 */
public enum FinishReason {
    /** 正常说完。 */
    END_TURN,
    /** 要求调用工具，等待工具结果后继续。 */
    TOOL_USE,
    /** 达到输出长度上限，回答被截断。 */
    MAX_TOKENS
}
```

`ToolCallDelta` 的字段和协议一一对应：`id`、`name` 只在第一段非空，`arguments` 分段到达。

#### `ChatResponse`、`ResponseAccumulator`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ChatResponse.java
package com.pubbge.liharness.llm;

import java.util.List;

/** 一次模型调用拼装完成的回复。 */
public record ChatResponse(
        String text, String reasoning, List<ToolCall> toolCalls, FinishReason finishReason, TokenUsage usage) {

    public ChatResponse {
        text = text == null ? "" : text;
        reasoning = reasoning == null ? "" : reasoning;
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        usage = usage == null ? TokenUsage.ZERO : usage;
    }

    public boolean hasToolCalls() {
        return !toolCalls.isEmpty();
    }
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ResponseAccumulator.java
package com.pubbge.liharness.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 把流片段拼装成 {@link ChatResponse}。 */
final class ResponseAccumulator {

    private final StringBuilder text = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private final Map<Integer, PartialToolCall> toolCalls = new TreeMap<>();
    private ChatChunk.Finished finished;

    void add(ChatChunk chunk) {
        if (chunk instanceof ChatChunk.TextDelta delta) {
            text.append(delta.text());
        } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
            reasoning.append(delta.text());
        } else if (chunk instanceof ChatChunk.ToolCallDelta delta) {
            toolCalls.computeIfAbsent(delta.index(), i -> new PartialToolCall()).merge(delta);
        } else if (chunk instanceof ChatChunk.Finished end) {
            finished = end;
        }
    }

    ChatResponse toResponse() {
        if (finished == null) {
            throw new ChatException(ChatException.Kind.PROTOCOL, "响应流在结束标记之前中断");
        }
        List<ToolCall> calls = new ArrayList<>(toolCalls.size());
        toolCalls.values().forEach(partial -> calls.add(partial.toToolCall()));
        return new ChatResponse(text.toString(), reasoning.toString(), calls, finished.reason(), finished.usage());
    }

    private static final class PartialToolCall {

        private String id;
        private String name;
        private final StringBuilder arguments = new StringBuilder();

        void merge(ChatChunk.ToolCallDelta delta) {
            if (delta.id() != null) {
                id = delta.id();
            }
            if (delta.name() != null) {
                name = delta.name();
            }
            if (delta.arguments() != null) {
                arguments.append(delta.arguments());
            }
        }

        ToolCall toToolCall() {
            if (id == null || name == null) {
                throw new ChatException(ChatException.Kind.PROTOCOL, "工具调用缺少 id 或 name");
            }
            return new ToolCall(id, name, arguments.toString());
        }
    }
}
```

按 `index` 归并工具调用片段：`TreeMap` 保证结果按 index 排序。拼完后如果缺 `id` 或 `name`，说明服务端的数据有问题，作为协议错误抛出。

### 2. `api/tool`

#### `Tool`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/Tool.java
package com.pubbge.liharness.tool;

import com.pubbge.liharness.kernel.Extension;

/** 提供给模型调用的工具。实现必须线程安全，同一实例会被多个回合并发调用。 */
public interface Tool extends Extension {

    /** 告诉模型这个工具做什么、什么时候该用。 */
    String description();

    /** 参数的 JSON Schema。 */
    String parameters();

    /**
     * 执行工具。抛出的异常会被工具管线转成错误结果交给模型，不会中断回合；
     * 取消时应抛出 {@link com.pubbge.liharness.cancel.CancelledException}。
     */
    ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception;
}
```

#### `ToolArguments`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolArguments.java
package com.pubbge.liharness.tool;

import java.util.Optional;

/**
 * 已解析的工具参数。取必填参数时缺失或类型不符会抛出 {@link IllegalArgumentException}，
 * 由工具管线转成错误结果交给模型。
 */
public interface ToolArguments {

    /** 模型给出的原始 JSON。 */
    String raw();

    String string(String name);

    Optional<String> optionalString(String name);

    long integer(String name);

    Optional<Long> optionalInteger(String name);

    boolean bool(String name, boolean defaultValue);
}
```

整数用 `long`：JSON 的数字没有 int/long 之分，用 `long` 不会溢出。布尔值总是要求给默认值：可选的开关很常见，必填的布尔参数很少。

#### `ToolResult`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolResult.java
package com.pubbge.liharness.tool;

import java.util.Objects;

/** 工具的执行结果，原样作为工具消息交给模型。失败时 output 应当说明原因，让模型能够自行纠正。 */
public record ToolResult(String output, boolean error) {

    public ToolResult {
        Objects.requireNonNull(output, "output");
    }

    public static ToolResult ok(String output) {
        return new ToolResult(output, false);
    }

    public static ToolResult error(String message) {
        return new ToolResult(message, true);
    }
}
```

#### `ToolContext`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolContext.java
package com.pubbge.liharness.tool;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.Session;

/** 一次工具调用的运行环境。 */
public interface ToolContext {

    /** 发起调用的会话。 */
    Session session();

    String turnId();

    /** 这次工具调用的 id，对应模型给出的 {@code ToolCall#id()}。 */
    String callId();

    CancellationToken cancel();

    /** 报告进度，界面上会实时显示。耗时较长的工具应当定期调用。 */
    void progress(String message);
}
```

[第 10 章](10-files-and-web.md)会加上工作区 `workspace()`，[第 15 章](15-agents.md)加上委派 `delegate()`。

#### `ToolFilter`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolFilter.java
package com.pubbge.liharness.tool;

import java.util.Set;

/**
 * 一个 Agent 能使用哪些工具。
 *
 * @param allowed 允许的工具名；为 null 表示不限制
 * @param denied  禁止的工具名，优先于 allowed
 */
public record ToolFilter(Set<String> allowed, Set<String> denied) {

    public static final ToolFilter ALL = new ToolFilter(null, Set.of());

    public ToolFilter {
        allowed = allowed == null ? null : Set.copyOf(allowed);
        denied = denied == null ? Set.of() : Set.copyOf(denied);
    }

    public static ToolFilter only(Set<String> names) {
        return new ToolFilter(names, Set.of());
    }

    public static ToolFilter except(Set<String> names) {
        return new ToolFilter(null, names);
    }

    public boolean permits(String toolName) {
        return !denied.contains(toolName) && (allowed == null || allowed.contains(toolName));
    }
}
```

`allowed` 为 null 表示"不限制"，空集合表示"什么都不允许"，这两者含义不同，所以用 null 而不是空集合表示不限制。`denied` 优先于 `allowed`。

#### `ToolInvoker`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/tool/ToolInvoker.java
package com.pubbge.liharness.tool;

import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;
import java.util.List;

/** 工具的调用入口：查找工具、解析参数、经过拦截器链执行。由内核提供。 */
public interface ToolInvoker {

    /** filter 允许的全部工具，按名字排序，保证发给模型的顺序稳定。 */
    List<ToolSpec> specs(ToolFilter filter);

    /**
     * 执行一次调用。不抛出业务异常：工具不存在、不被允许、参数错误、执行失败都以错误结果返回。
     *
     * @throws com.pubbge.liharness.cancel.CancelledException 调用被取消
     */
    ToolResult invoke(ToolCall call, ToolFilter filter, ToolContext context);
}
```

工具的调用入口，由内核以服务的形式提供。Agent 不直接调用 `Tool.invoke`，而是通过它：查找、过滤、参数解析、异常转换都在这里统一处理。

`specs` 按名字排序：保证每次发给模型的工具列表顺序一致。工具列表是请求的前缀部分，顺序一变，服务端的**前缀缓存**就失效了（DeepSeek 等服务对重复的前缀有缓存折扣）。

### 3. `api/session` 与 `api/kernel`

`LiveUpdate` 加上两种工具进度：

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/LiveUpdate.java
package com.pubbge.liharness.session;

/** 回合进行中的实时进度，只推送给在线订阅者，不写入会话日志。完整内容最终会以 {@link SessionEvent} 落盘。 */
public sealed interface LiveUpdate {

    record TextDelta(String text) implements LiveUpdate {
    }

    record ReasoningDelta(String text) implements LiveUpdate {
    }

    record ToolCallStarted(String callId, String toolName, String arguments) implements LiveUpdate {
    }

    record ToolProgress(String callId, String message) implements LiveUpdate {
    }
}
```

`SessionEvent` 加上 `ToolCallFinished`：

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
@@ -2,6 +2,8 @@
 
 import com.pubbge.liharness.llm.TokenUsage;
 import com.pubbge.liharness.llm.ToolCall;
+import com.pubbge.liharness.tool.ToolResult;
+import java.time.Duration;
 import java.util.List;
 
 /**
@@ -31,6 +33,10 @@
         }
     }
 
+    record ToolCallFinished(String callId, String toolName, ToolResult result, Duration duration)
+            implements SessionEvent {
+    }
+
     /** 回合结束。每个 {@link TurnStarted} 都恰好对应一个这条事件。 */
     record TurnFinished(String turnId, TurnOutcome outcome, String error, TokenUsage usage) implements SessionEvent {
     }
```

`TurnOutcome` 加上 `MAX_STEPS`：

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/TurnOutcome.java
package com.pubbge.liharness.session;

/** 一个回合的结局。 */
public enum TurnOutcome {
    COMPLETED,
    CANCELLED,
    FAILED,
    /** 达到单回合最大步数被中止。 */
    MAX_STEPS,
    /** 模型输出被截断。 */
    MAX_TOKENS
}
```

`ExtensionPoints` 加上 `TOOL`：

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
@@ -3,6 +3,7 @@
 import com.pubbge.liharness.agent.Agent;
 import com.pubbge.liharness.llm.ModelProvider;
 import com.pubbge.liharness.observe.Inspector;
+import com.pubbge.liharness.tool.Tool;
 
 /** 内核定义的扩展点。 */
 public final class ExtensionPoints {
@@ -10,6 +11,9 @@
     /** 模型服务商。名字即 {@code ModelId} 的服务商部分。 */
     public static final ExtensionPoint<ModelProvider> MODEL_PROVIDER =
         ExtensionPoint.of("model-provider", ModelProvider.class);
+
+    /** 提供给模型调用的工具。 */
+    public static final ExtensionPoint<Tool> TOOL = ExtensionPoint.of("tool", Tool.class);
 
     /** 观测面板的数据来源。 */
     public static final ExtensionPoint<Inspector> INSPECTOR = ExtensionPoint.of("inspector", Inspector.class);
```

### 4. `runtime/tool`

#### `JsonToolArguments`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/tool/JsonToolArguments.java
package com.pubbge.liharness.runtime.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.tool.ToolArguments;
import java.util.Optional;

/**
 * 基于 JSON 对象的 {@link ToolArguments}。
 *
 * <p>为容忍模型的常见输出：数字参数接受写成字符串的整数，字符串参数接受数字和布尔值。
 */
final class JsonToolArguments implements ToolArguments {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String raw;
    private final JsonNode root;

    /**
     * @throws IllegalArgumentException raw 不是 JSON 对象
     */
    JsonToolArguments(String raw) {
        this.raw = raw;
        try {
            JsonNode parsed = MAPPER.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            if (!parsed.isObject()) {
                throw new IllegalArgumentException("参数必须是 JSON 对象");
            }
            this.root = parsed;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("参数不是合法的 JSON：" + e.getOriginalMessage(), e);
        }
    }

    @Override
    public String raw() {
        return raw;
    }

    @Override
    public String string(String name) {
        return optionalString(name).orElseThrow(() -> new IllegalArgumentException("缺少参数 " + name));
    }

    @Override
    public Optional<String> optionalString(String name) {
        JsonNode node = root.get(name);
        if (node == null || node.isNull()) {
            return Optional.empty();
        }
        if (node.isValueNode()) {
            return Optional.of(node.asText());
        }
        throw new IllegalArgumentException("参数 " + name + " 应为字符串");
    }

    @Override
    public long integer(String name) {
        return optionalInteger(name).orElseThrow(() -> new IllegalArgumentException("缺少参数 " + name));
    }

    @Override
    public Optional<Long> optionalInteger(String name) {
        JsonNode node = root.get(name);
        if (node == null || node.isNull()) {
            return Optional.empty();
        }
        if (node.canConvertToLong() && node.isIntegralNumber()) {
            return Optional.of(node.asLong());
        }
        if (node.isTextual()) {
            try {
                return Optional.of(Long.parseLong(node.asText().trim()));
            } catch (NumberFormatException e) {
                // 落到下面统一报错
            }
        }
        throw new IllegalArgumentException("参数 " + name + " 应为整数");
    }

    @Override
    public boolean bool(String name, boolean defaultValue) {
        JsonNode node = root.get(name);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isTextual() && (node.asText().equalsIgnoreCase("true") || node.asText().equalsIgnoreCase("false"))) {
            return Boolean.parseBoolean(node.asText());
        }
        throw new IllegalArgumentException("参数 " + name + " 应为 true 或 false");
    }
}
```

**对模型的输出要宽容。** 模型经常把数字写成字符串（`"limit": "10"`），或者把应该是字符串的参数写成数字（`"code": 404`）。只要意思明确，就接受。不宽容的话，模型会因为格式问题反复重试，浪费步数。

参数为空字符串时当作 `{}`：有的模型对没有参数的工具会输出空字符串。

#### `ToolPipeline`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/tool/ToolPipeline.java
package com.pubbge.liharness.runtime.tool;

import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolFilter;
import com.pubbge.liharness.tool.ToolInvoker;
import com.pubbge.liharness.tool.ToolResult;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * 内核提供的 {@link ToolInvoker}：查找工具 → 解析参数 → 执行工具 → 把异常转成错误结果。
 *
 * <p>每次调用都读取扩展点的实时视图，插件新增或撤销工具后立即生效。错误结果的文字面向模型，
 * 要说清楚错在哪、怎么改，模型据此自行纠正。
 */
public final class ToolPipeline implements ToolInvoker {

    private final Extensions<Tool> tools;

    public ToolPipeline(Extensions<Tool> tools) {
        this.tools = tools;
    }

    @Override
    public List<ToolSpec> specs(ToolFilter filter) {
        return tools.all().stream()
            .filter(tool -> filter.permits(tool.name()))
            .sorted(Comparator.comparing(Tool::name))
            .map(tool -> new ToolSpec(tool.name(), tool.description(), tool.parameters()))
            .toList();
    }

    @Override
    public ToolResult invoke(ToolCall call, ToolFilter filter, ToolContext context) {
        Optional<Tool> tool = tools.find(call.name());
        if (tool.isEmpty() || !filter.permits(call.name())) {
            String available = String.join(", ", specs(filter).stream().map(ToolSpec::name).toList());
            return ToolResult.error("没有名为 " + call.name() + " 的工具。可用的工具：" + available);
        }
        ToolArguments arguments;
        try {
            arguments = new JsonToolArguments(call.arguments());
        } catch (IllegalArgumentException e) {
            return ToolResult.error(e.getMessage());
        }
        try {
            ToolResult result = tool.get().invoke(arguments, context);
            return result == null ? ToolResult.error("工具没有返回结果") : result;
        } catch (CancelledException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            return ToolResult.error("参数错误：" + e.getMessage());
        } catch (Exception e) {
            return ToolResult.error("工具执行失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }
}
```

- 每次调用都读扩展点的实时视图：插件新增或撤销工具后立即生效。
- 工具不存在时，错误信息里列出**可用的**工具，模型可以据此改正。
- `IllegalArgumentException` 单独处理成"参数错误"：工具里用 `arguments.string()` 取必填参数时抛的就是它。
- `CancelledException` 原样抛出，其余异常都变成错误结果。
- 工具返回 null 也兜底成错误结果。

#### `MessageProjection`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/session/MessageProjection.java
package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把会话日志投影成模型消息。
 *
 * <ul>
 *   <li>最后一次 {@link SessionEvent.HistoryCleared} 之前的内容全部忽略；</li>
 *   <li>助手消息中的每个工具调用后面都有对应的工具消息：没有结果的调用（回合中途结束）补一条"未执行"的错误结果；
 *       找不到对应调用的结果被丢弃。</li>
 * </ul>
 */
final class MessageProjection {

    static final String NOT_EXECUTED = "未执行：回合在执行这个工具之前结束了";

    private MessageProjection() {
    }

    static List<Message> project(List<SessionEntry> entries) {
        int start = 0;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).event() instanceof SessionEvent.HistoryCleared) {
                start = i + 1;
                break;
            }
        }
        List<Message> messages = new ArrayList<>();
        Map<String, Boolean> pending = new LinkedHashMap<>();
        for (int i = start; i < entries.size(); i++) {
            SessionEvent event = entries.get(i).event();
            if (event instanceof SessionEvent.UserMessage user) {
                closePending(messages, pending);
                messages.add(Message.user(user.text()));
            } else if (event instanceof SessionEvent.AssistantMessage assistant) {
                closePending(messages, pending);
                if (assistant.text().isEmpty() && assistant.toolCalls().isEmpty()) {
                    continue;
                }
                messages.add(Message.assistant(assistant.text(), assistant.toolCalls()));
                for (ToolCall call : assistant.toolCalls()) {
                    pending.put(call.id(), Boolean.TRUE);
                }
            } else if (event instanceof SessionEvent.ToolCallFinished finished && pending.remove(finished.callId()) != null) {
                messages.add(Message.toolResult(finished.callId(), finished.result().output(), finished.result().error()));
            }
        }
        closePending(messages, pending);
        return messages;
    }

    private static void closePending(List<Message> messages, Map<String, Boolean> pending) {
        pending.keySet().forEach(callId -> messages.add(Message.toolResult(callId, NOT_EXECUTED, true)));
        pending.clear();
    }
}
```

对照上面"有调用必有结果"的设计看：`pending` 是待配对的调用 id（`LinkedHashMap` 保持顺序），`closePending` 在合适的时机补上"未执行"。

`Session.messages()` 的注释也补上这条保证：

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/session/Session.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/session/Session.java
@@ -21,6 +21,9 @@
     /** 发布一条实时进度，不持久化。 */
     void publish(LiveUpdate update);
 
-    /** 由会话日志投影出的模型消息。 */
+    /**
+     * 由会话日志投影出的模型消息。保证每个工具调用都有对应的结果：
+     * 回合中途结束时，未执行的调用会补上一条"未执行"的错误结果。
+     */
     List<Message> messages();
 }
```

#### `Harness`

把 `ToolPipeline` 作为 `ToolInvoker` 服务注册：

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
@@ -17,7 +17,9 @@
 import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
 import com.pubbge.liharness.runtime.llm.ProviderModelCatalog;
 import com.pubbge.liharness.runtime.session.EventSourcedSessions;
+import com.pubbge.liharness.runtime.tool.ToolPipeline;
 import com.pubbge.liharness.session.Sessions;
+import com.pubbge.liharness.tool.ToolInvoker;
 import java.nio.file.Path;
 import java.time.Clock;
 import java.util.ArrayList;
@@ -32,8 +34,8 @@
 /**
  * 一个运行中的 LiHarness 实例：内核、内核服务和已安装的插件。
  *
- * <p>启动时先把内核服务（{@link Credentials}、{@link Sessions}、{@link ModelCatalog}）注册到服务表，
- * 再按顺序安装插件。外层（如 HTTP 服务）只通过这个类访问内核。
+ * <p>启动时先把内核服务（{@link Credentials}、{@link Sessions}、{@link ToolInvoker}、{@link ModelCatalog}）
+ * 注册到服务表，再按顺序安装插件。外层（如 HTTP 服务）只通过这个类访问内核。
  */
 public final class Harness implements AutoCloseable {
 
@@ -63,6 +65,7 @@
         services.provide(Credentials.class, credentials);
         services.provide(Sessions.class, sessions);
         services.provide(ModelCatalog.class, models);
+        services.provide(ToolInvoker.class, new ToolPipeline(extensions.extensions(ExtensionPoints.TOOL)));
         builder.plugins.forEach(plugins::install);
     }
 
```

### 5. `plugins/openai`：协议里的工具调用

#### `OpenAiRequests`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiRequests.java
package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;

/** 把 {@link ChatRequest} 转成 Chat Completions 的请求体。 */
final class OpenAiRequests {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpenAiRequests() {
    }

    static String body(String model, ChatRequest request, String reasoningEffort) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", model);
        body.put("stream", true);
        body.putObject("stream_options").put("include_usage", true);
        body.put("max_tokens", request.maxOutputTokens());
        if (reasoningEffort != null) {
            body.put("reasoning_effort", reasoningEffort);
        }
        ArrayNode messages = body.putArray("messages");
        if (!request.systemPrompt().isEmpty()) {
            messages.addObject().put("role", "system").put("content", request.systemPrompt());
        }
        request.messages().forEach(message -> addMessage(messages, message));
        if (!request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            request.tools().forEach(spec -> addTool(tools, spec));
        }
        return body.toString();
    }

    private static void addMessage(ArrayNode messages, Message message) {
        ObjectNode node = messages.addObject();
        switch (message.role()) {
            case USER -> node.put("role", "user").put("content", message.text());
            case TOOL -> node.put("role", "tool").put("tool_call_id", message.toolCallId()).put("content", message.text());
            case ASSISTANT -> {
                node.put("role", "assistant");
                if (message.text().isEmpty() && !message.toolCalls().isEmpty()) {
                    node.putNull("content");
                } else {
                    node.put("content", message.text());
                }
                if (!message.toolCalls().isEmpty()) {
                    ArrayNode calls = node.putArray("tool_calls");
                    for (ToolCall call : message.toolCalls()) {
                        ObjectNode item = calls.addObject().put("id", call.id()).put("type", "function");
                        item.putObject("function").put("name", call.name()).put("arguments", call.arguments());
                    }
                }
            }
        }
    }

    private static void addTool(ArrayNode tools, ToolSpec spec) {
        ObjectNode function = tools.addObject().put("type", "function").putObject("function");
        function.put("name", spec.name()).put("description", spec.description());
        try {
            function.set("parameters", MAPPER.readTree(spec.parameters()));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("工具 " + spec.name() + " 的参数 Schema 不是合法的 JSON", e);
        }
    }
}
```

- 助手消息只有工具调用、没有正文时，`content` 写 `null` 而不是空字符串：有些服务对 `"content": ""` 加 `tool_calls` 的组合会报错。
- 工具的 `parameters` 是一段 JSON 文本，要用 `readTree` 解析成节点再放进去，否则会被当成一个字符串。Schema 写错了在这里就会发现。

#### `OpenAiChatStream`

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiChatStream.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiChatStream.java
@@ -21,7 +21,8 @@
  * 把 SSE 响应体解析成 {@link ChatChunk}。一个 SSE 事件可能产生多个片段，多出来的先缓存，下次 {@link #next()} 再返回。
  *
  * <p>结束标记 {@link ChatChunk.Finished} 在收到 {@code [DONE]} 或流结束时发出：用量通常在最后一个事件里单独到达，
- * 所以不能一看到 finish_reason 就结束。
+ * 所以不能一看到 finish_reason 就结束。部分服务在返回工具调用时 finish_reason 仍写 stop，这里按是否出现过
+ * 工具调用来纠正。
  *
  * <p>超过 idleTimeout 没有收到任何数据时以 TIMEOUT 失败；取消令牌被取消时关闭连接，使阻塞的读取立即返回。
  */
@@ -36,6 +37,7 @@
     private final Deque<ChatChunk> pending = new ArrayDeque<>();
     private String finishReason;
     private TokenUsage usage = TokenUsage.ZERO;
+    private boolean sawToolCall;
     private boolean finished;
     private volatile boolean timedOut;
 
@@ -109,6 +111,12 @@
         JsonNode delta = choice.path("delta");
         text(delta, "reasoning_content").ifPresent(t -> pending.add(new ChatChunk.ReasoningDelta(t)));
         text(delta, "content").ifPresent(t -> pending.add(new ChatChunk.TextDelta(t)));
+        for (JsonNode call : delta.path("tool_calls")) {
+            sawToolCall = true;
+            JsonNode function = call.path("function");
+            pending.add(new ChatChunk.ToolCallDelta(call.path("index").asInt(0), textOrNull(call, "id"),
+                textOrNull(function, "name"), textOrNull(function, "arguments")));
+        }
         if (choice.hasNonNull("finish_reason")) {
             finishReason = choice.get("finish_reason").asText();
         }
@@ -126,6 +134,9 @@
     }
 
     private FinishReason reason() {
+        if (sawToolCall || "tool_calls".equals(finishReason) || "function_call".equals(finishReason)) {
+            return FinishReason.TOOL_USE;
+        }
         return "length".equals(finishReason) ? FinishReason.MAX_TOKENS : FinishReason.END_TURN;
     }
 
@@ -142,6 +153,11 @@
         return value == null || value.isNull() || value.asText().isEmpty() ? Optional.empty() : Optional.of(value.asText());
     }
 
+    private static String textOrNull(JsonNode node, String field) {
+        JsonNode value = node.get(field);
+        return value == null || value.isNull() ? null : value.asText();
+    }
+
     private static String abbreviate(String text) {
         return text.length() > 200 ? text.substring(0, 200) + "…" : text;
     }
```

- 把 `delta.tool_calls` 的每一项转成 `ToolCallDelta`。
- **结束原因的纠正**：有些兼容服务返回工具调用时 `finish_reason` 仍然写 `stop`。只要流里出现过工具调用，就认为是 `TOOL_USE`。

### 6. `plugins/mock`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mock/MockChatModel.java
package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatStream;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.Role;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.Tokens;
import com.pubbge.liharness.llm.ToolSpec;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 不联网的演示模型：按输入中的关键词返回符合协议的工具调用，拿到工具结果后把它们组织成回答。
 * 协议是真的，智能是演的，用来在没有 API Key 时完整观察 Agent 的执行过程。
 *
 * <p>只看本轮用户输入之后的消息：还没有工具结果时按关键词决定调用哪个工具，有了结果就给出最终回答。
 */
final class MockChatModel implements ChatModel {

    private static final Pattern EXPRESSION = Pattern.compile("[-+*/().\\d\\s]*\\d\\s*[-+*/]\\s*[-+*/().\\d\\s]*\\d\\)?");
    private static final Pattern CITY = Pattern.compile("北京|上海|广州|深圳|杭州|成都|西安|新加坡");
    private static final long CHUNK_DELAY_MILLIS = 15;

    @Override
    public ChatStream stream(ChatRequest request, CancellationToken cancel) {
        List<Message> turn = currentTurn(request.messages());
        String input = turn.isEmpty() ? "" : turn.get(0).text();
        List<String> observations = turn.stream().filter(m -> m.role() == Role.TOOL).map(Message::text).toList();
        Set<String> tools = request.tools().stream().map(ToolSpec::name).collect(Collectors.toSet());

        List<ChatChunk> chunks = new ArrayList<>();
        Call call = observations.isEmpty() ? chooseTool(input, tools) : null;
        long promptTokens = request.messages().stream().mapToLong(m -> Tokens.estimate(m.text())).sum()
            + Tokens.estimate(request.systemPrompt());
        if (call != null) {
            chunks.add(new ChatChunk.ToolCallDelta(0, "call_" + call.tool + "_" + turn.size(), call.tool, call.arguments));
            chunks.add(new ChatChunk.Finished(FinishReason.TOOL_USE, new TokenUsage(promptTokens, 20)));
        } else {
            String answer = observations.isEmpty() ? chat(input)
                : "（Mock 模型）根据工具返回：" + String.join("；", observations) + "。以上来自真实的工具执行链路，右侧时序图可以看到完整过程。";
            for (int i = 0; i < answer.length(); i += 3) {
                chunks.add(new ChatChunk.TextDelta(answer.substring(i, Math.min(answer.length(), i + 3))));
            }
            chunks.add(new ChatChunk.Finished(FinishReason.END_TURN, new TokenUsage(promptTokens, Tokens.estimate(answer))));
        }
        return new ScriptedStream(chunks, cancel, CHUNK_DELAY_MILLIS);
    }

    private static Call chooseTool(String input, Set<String> tools) {
        Matcher expression = EXPRESSION.matcher(input);
        if (tools.contains("calculator") && expression.find()) {
            return new Call("calculator", json("expression", expression.group().strip()));
        }
        if (tools.contains("subagent") && containsAny(input, "调研", "研究", "子代理")) {
            return new Call("subagent", json("task", input + "（请基于工具事实给出精炼结论）"));
        }
        if (tools.contains("get_weather") && input.contains("天气")) {
            Matcher city = CITY.matcher(input);
            return new Call("get_weather", json("city", city.find() ? city.group() : "北京"));
        }
        if (tools.contains("get_time") && containsAny(input, "几点", "时间", "日期")) {
            return new Call("get_time", "{}");
        }
        if (tools.contains("memory") && containsAny(input, "记住", "记一下")) {
            String fact = input.replaceFirst(".*?(记住|记一下)[:：]?", "").replaceFirst("[。！!？?\\s]+$", "").strip();
            return new Call("memory", "{\"command\":\"write\",\"key\":\"用户嘱托\",\"value\":" + quote(fact.isEmpty() ? input : fact) + "}");
        }
        if (tools.contains("memory") && containsAny(input, "刚才", "嘱托", "还记得")) {
            return new Call("memory", "{\"command\":\"keys\"}");
        }
        if (tools.contains("todo") && containsAny(input, "待办", "todo", "计划")) {
            if (containsAny(input, "列", "哪些", "查看")) {
                return new Call("todo", "{\"action\":\"list\"}");
            }
            return new Call("todo", "{\"action\":\"add\",\"item\":" + quote(abbreviate(input, 30)) + "}");
        }
        if (tools.contains("run_command") && containsAny(input, "执行命令", "运行命令")) {
            String command = input.replaceFirst(".*?(执行命令|运行命令)[:：]?\\s*", "").replaceFirst("[。！!？?\\s]+$", "").strip();
            return new Call("run_command", json("command", command.isEmpty() ? "uname -a" : command));
        }
        return null;
    }

    private static String chat(String input) {
        if (input.isBlank()) {
            return "（Mock 模型）请输入内容。";
        }
        if (input.contains("你是谁")) {
            return "（Mock 模型）我是不联网的演示模型：协议是真的（OpenAI tools 格式），智能是演的。在设置里添加模型服务商后即可换成真实模型。";
        }
        return "（Mock 模型）已收到：" + abbreviate(input, 60) + "。当前是演示模式，天气、计算、时间、记忆、待办、调研、执行命令类的问题会触发真实的工具链路（现在是 "
            + LocalTime.now().truncatedTo(ChronoUnit.MINUTES) + "）。";
    }

    /** 最后一条用户消息及其之后的消息。 */
    private static List<Message> currentTurn(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role() == Role.USER) {
                return messages.subList(i, messages.size());
            }
        }
        return List.of();
    }

    private static boolean containsAny(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static String abbreviate(String text, int length) {
        String line = text.strip();
        return line.length() > length ? line.substring(0, length) + "…" : line;
    }

    private static String json(String key, String value) {
        return "{" + quote(key) + ":" + quote(value) + "}";
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.append('"').toString();
    }

    private record Call(String tool, String arguments) {
    }
}
```

- `currentTurn` 只看最后一条用户消息及其之后的消息：还没有工具结果就按关键词选工具，有了结果就组织回答。
- `chooseTool` 只选请求里有的工具。
- 手写的 `quote` 做 JSON 字符串转义：plugins 模块有 Jackson，但这里只需要拼一个很小的 JSON，手写更直观。

### 7. `plugins`：三个工具

#### `time`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/time/CurrentTimeTool.java
package com.pubbge.liharness.plugins.time;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;

/** 返回当前时间。可选参数 timezone 为 IANA 时区名，缺省时使用本机时区。 */
final class CurrentTimeTool implements Tool {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Clock clock;

    CurrentTimeTool(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String name() {
        return "get_time";
    }

    @Override
    public String description() {
        return "获取当前日期和时间。用户问到现在几点、今天几号、星期几、时间间隔时使用。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"timezone":{"type":"string","description":"IANA 时区名，例如 Asia/Singapore；不填则使用本机时区"}}}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        ZoneId zone;
        try {
            zone = arguments.optionalString("timezone").filter(z -> !z.isBlank()).map(ZoneId::of).orElse(clock.getZone());
        } catch (DateTimeException e) {
            return ToolResult.error("无法识别的时区：" + arguments.optionalString("timezone").orElse("") + "，请使用 IANA 时区名，例如 Asia/Shanghai");
        }
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(zone));
        return ToolResult.ok(now.format(FORMAT) + " " + now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.CHINA)
            + "（" + zone.getId() + "）");
    }
}
```

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/time/TimePlugin.java
package com.pubbge.liharness.plugins.time;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.time.Clock;

/** 登记 {@code get_time} 工具。 */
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

`Clock` 从构造器传入：测试时可以传一个固定的时钟。时区参数非法时返回错误结果，并给出正确的示例。

#### `calculator`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/calculator/Arithmetic.java
package com.pubbge.liharness.plugins.calculator;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * 四则运算求值，用递归下降解析：表达式 = 项 {(+|-) 项}，项 = 因子 {(*|/) 因子}，因子 = [-] (数字 | ( 表达式 ))。
 * 用 BigDecimal 计算，避免 0.1 + 0.2 这类二进制浮点误差。
 */
final class Arithmetic {

    private static final MathContext PRECISION = new MathContext(20, RoundingMode.HALF_EVEN);

    private final String text;
    private int position;

    private Arithmetic(String text) {
        this.text = text;
    }

    /**
     * @throws IllegalArgumentException 表达式不合法或除以零
     */
    static BigDecimal evaluate(String expression) {
        Arithmetic parser = new Arithmetic(expression.replace('×', '*').replace('÷', '/').replace('（', '(').replace('）', ')'));
        BigDecimal value = parser.expression();
        parser.skipSpaces();
        if (parser.position != parser.text.length()) {
            throw new IllegalArgumentException("表达式在第 " + (parser.position + 1) + " 个字符处无法识别：" + expression);
        }
        return value;
    }

    static String format(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0).toPlainString() : stripped.toPlainString();
    }

    private BigDecimal expression() {
        BigDecimal value = term();
        while (true) {
            if (accept('+')) {
                value = value.add(term());
            } else if (accept('-')) {
                value = value.subtract(term());
            } else {
                return value;
            }
        }
    }

    private BigDecimal term() {
        BigDecimal value = factor();
        while (true) {
            if (accept('*')) {
                value = value.multiply(factor());
            } else if (accept('/')) {
                BigDecimal divisor = factor();
                if (divisor.signum() == 0) {
                    throw new IllegalArgumentException("不能除以零");
                }
                value = value.divide(divisor, PRECISION);
            } else {
                return value;
            }
        }
    }

    private BigDecimal factor() {
        if (accept('-')) {
            return factor().negate();
        }
        if (accept('(')) {
            BigDecimal value = expression();
            if (!accept(')')) {
                throw new IllegalArgumentException("缺少右括号");
            }
            return value;
        }
        skipSpaces();
        int start = position;
        while (position < text.length() && (Character.isDigit(text.charAt(position)) || text.charAt(position) == '.')) {
            position++;
        }
        if (start == position) {
            throw new IllegalArgumentException("第 " + (position + 1) + " 个字符处应为数字");
        }
        return new BigDecimal(text.substring(start, position));
    }

    private boolean accept(char expected) {
        skipSpaces();
        if (position < text.length() && text.charAt(position) == expected) {
            position++;
            return true;
        }
        return false;
    }

    private void skipSpaces() {
        while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
            position++;
        }
    }
}
```

一个只支持加减乘除和括号的**递归下降解析器**。为什么不用 JavaScript 引擎或者 `ScriptEngine` 计算表达式？那等于让模型执行任意代码。自己写一个只认数字和四则运算的解析器，什么都执行不了。

用 `BigDecimal` 计算，避免 `0.1 + 0.2 = 0.30000000000000004`。除法按 20 位有效数字（`MathContext(20, HALF_EVEN)`）计算，输出时去掉末尾的 0，并且不用科学计数法（`toPlainString`）。

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/calculator/CalculatorTool.java
package com.pubbge.liharness.plugins.calculator;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;

/** 计算一个四则运算表达式。 */
final class CalculatorTool implements Tool {

    @Override
    public String name() {
        return "calculator";
    }

    @Override
    public String description() {
        return "计算一个四则运算表达式，支持 + - * / 和括号，例如 (12+8)*3。需要精确计算时使用，不要心算。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"expression":{"type":"string","description":"四则运算表达式"}},"required":["expression"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        String expression = arguments.string("expression");
        return ToolResult.ok(expression + " = " + Arithmetic.format(Arithmetic.evaluate(expression)));
    }
}
```

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/calculator/CalculatorPlugin.java
package com.pubbge.liharness.plugins.calculator;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记 calculator 工具。 */
public final class CalculatorPlugin implements Plugin {

    @Override
    public String id() {
        return "calculator";
    }

    @Override
    public String description() {
        return "让模型精确计算四则运算";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new CalculatorTool());
    }
}
```

#### `weather`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/weather/WeatherTool.java
package com.pubbge.liharness.plugins.weather;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;

/** 按城市名生成稳定的演示天气：同一个城市每次结果相同。 */
final class WeatherTool implements Tool {

    private static final String[] SKIES = {"晴", "多云", "阴", "小雨"};

    @Override
    public String name() {
        return "get_weather";
    }

    @Override
    public String description() {
        return "查询指定城市的天气（演示数据，并非真实天气）。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"city":{"type":"string","description":"城市名，例如 北京"}},"required":["city"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        String city = arguments.string("city").strip();
        int seed = Math.abs(city.hashCode());
        return ToolResult.ok(city + " " + SKIES[seed % SKIES.length] + "，" + (18 + seed % 15) + "℃，湿度 "
            + (40 + seed % 40) + "%（演示数据）");
    }
}
```

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/weather/WeatherPlugin.java
package com.pubbge.liharness.plugins.weather;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记 get_weather 工具。返回的是演示数据，用来体验工具调用，不是真实天气。 */
public final class WeatherPlugin implements Plugin {

    @Override
    public String id() {
        return "weather";
    }

    @Override
    public String description() {
        return "查询城市天气（演示数据）";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new WeatherTool());
    }
}
```

演示数据：按城市名的哈希值生成，同一个城市每次结果相同。说明里写明"并非真实天气"，模型会如实告诉用户。

### 8. `plugins/agentloop`

#### `AgentLoopSettings`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopSettings.java
package com.pubbge.liharness.plugins.agentloop;

/**
 * agent-loop 插件的配置。
 *
 * @param defaultMaxSteps 单回合最多调用模型的次数
 */
record AgentLoopSettings(Integer defaultMaxSteps) {

    static final int MAX_STEPS = 50;

    int maxSteps() {
        return defaultMaxSteps == null || defaultMaxSteps <= 0 ? MAX_STEPS : defaultMaxSteps;
    }
}
```

#### `AgentLoop`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentRun;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatResponse;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.llm.Tokens;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;
import com.pubbge.liharness.session.ContextUsage;
import com.pubbge.liharness.session.LiveUpdate;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.TurnOutcome;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolFilter;
import com.pubbge.liharness.tool.ToolInvoker;
import com.pubbge.liharness.tool.ToolResult;
import java.time.Duration;
import java.util.List;

/**
 * 通用的对话 Agent：调用模型 → 执行它要求的工具 → 把结果追加进会话 → 再调用模型，
 * 直到模型不再要求调用工具、达到最大步数或被取消。
 *
 * <p>无状态：每一步都从会话日志投影出消息，同一实例可以同时服务多个会话。每次调用模型前记录上下文构成。
 */
final class AgentLoop implements Agent {

    private final int maxSteps;
    private final ModelCatalog models;
    private final ToolInvoker tools;

    AgentLoop(int maxSteps, ModelCatalog models, ToolInvoker tools) {
        this.maxSteps = maxSteps;
        this.models = models;
        this.tools = tools;
    }

    @Override
    public String name() {
        return "default";
    }

    @Override
    public String description() {
        return "通用助手：对话、调用工具完成任务";
    }

    @Override
    public void run(AgentRun run) {
        Session session = run.session();
        ResolvedModel model = models.resolve(models.defaultModel());
        for (int step = 1; step <= maxSteps; step++) {
            run.cancel().throwIfCancelled();
            String system = "";
            List<ToolSpec> specs = tools.specs(ToolFilter.ALL);
            List<Message> messages = session.messages();
            ChatRequest request = new ChatRequest(system, messages, specs, model.info().maxOutputTokens());
            session.append(new SessionEvent.ModelCalled(step, model.id().toString(), measure(system, specs, messages)), name());

            ChatResponse response = model.model().stream(request, run.cancel()).collect(chunk -> forward(session, chunk));
            session.append(new SessionEvent.AssistantMessage(response.text(), response.reasoning(), response.toolCalls(),
                response.usage(), model.id().toString()), name());

            if (!response.hasToolCalls()) {
                if (response.finishReason() == FinishReason.MAX_TOKENS) {
                    run.endWith(TurnOutcome.MAX_TOKENS, "回答达到输出长度上限被截断了，可以回复“继续”让它接着写。");
                }
                return;
            }
            for (ToolCall call : response.toolCalls()) {
                runTool(run, call);
            }
        }
        run.endWith(TurnOutcome.MAX_STEPS,
            "已达到单回合最大步数 " + maxSteps + "，回合被中止。可以回复“继续”让它接着做。");
    }

    private void runTool(AgentRun run, ToolCall call) {
        Session session = run.session();
        session.publish(new LiveUpdate.ToolCallStarted(call.id(), call.name(), call.arguments()));
        long start = System.nanoTime();
        ToolResult result = tools.invoke(call, ToolFilter.ALL, new LoopToolContext(run, call.id()));
        session.append(new SessionEvent.ToolCallFinished(call.id(), call.name(), result,
            Duration.ofNanos(System.nanoTime() - start)), name());
    }

    private static void forward(Session session, ChatChunk chunk) {
        if (chunk instanceof ChatChunk.TextDelta delta) {
            session.publish(new LiveUpdate.TextDelta(delta.text()));
        } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
            session.publish(new LiveUpdate.ReasoningDelta(delta.text()));
        }
    }

    /** 按来源拆分这次调用的上下文。 */
    static ContextUsage measure(String system, List<ToolSpec> specs, List<Message> messages) {
        long toolTokens = specs.stream()
            .mapToLong(s -> Tokens.estimate(s.name()) + Tokens.estimate(s.description()) + Tokens.estimate(s.parameters()))
            .sum();
        int users = 0;
        int assistants = 0;
        int results = 0;
        long userTokens = 0;
        long assistantTokens = 0;
        long resultTokens = 0;
        for (Message message : messages) {
            switch (message.role()) {
                case USER -> {
                    users++;
                    userTokens += Tokens.estimate(message.text());
                }
                case ASSISTANT -> {
                    assistants++;
                    assistantTokens += Tokens.estimate(message.text());
                    for (ToolCall call : message.toolCalls()) {
                        assistantTokens += Tokens.estimate(call.name()) + Tokens.estimate(call.arguments());
                    }
                }
                case TOOL -> {
                    results++;
                    resultTokens += Tokens.estimate(message.text());
                }
            }
        }
        return new ContextUsage(new ContextUsage.Part(system.isEmpty() ? 0 : 1, Tokens.estimate(system)),
            new ContextUsage.Part(specs.size(), toolTokens), new ContextUsage.Part(users, userTokens),
            new ContextUsage.Part(assistants, assistantTokens), new ContextUsage.Part(results, resultTokens));
    }

    /** 交给工具的运行环境：进度推给界面。 */
    private record LoopToolContext(AgentRun run, String callId) implements ToolContext {

        @Override
        public Session session() {
            return run.session();
        }

        @Override
        public String turnId() {
            return run.turnId();
        }

        @Override
        public CancellationToken cancel() {
            return run.cancel();
        }

        @Override
        public void progress(String message) {
            run.session().publish(new LiveUpdate.ToolProgress(callId, message));
        }
    }
}
```

对照上面的流程图看 `run`：

- 模型在循环外解析一次：一个回合内使用同一个模型。
- 每一步：检查取消 → 取工具列表 → 投影消息 → 追加 `ModelCalled` → 调用模型 → 追加 `AssistantMessage` → 没有工具调用就结束，有就逐个执行。
- 循环正常走完（达到最大步数）时以 `MAX_STEPS` 结束。

`runTool`：先推送 `ToolCallStarted`，执行，再追加带耗时的 `ToolCallFinished`。用 `System.nanoTime()` 计时。

`LoopToolContext` 是交给工具的运行环境，一个 record 就够了：进度推给界面，其余从 `AgentRun` 取。

`measure` 现在统计全部五个部分：工具定义的 token 数是名字、说明和 Schema 加起来。

#### `AgentLoopPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopPlugin.java
package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.tool.ToolInvoker;
import java.util.Set;

/** 登记默认的 Agent {@code default}，由 {@link AgentLoop} 驱动。 */
public final class AgentLoopPlugin implements Plugin {

    @Override
    public String id() {
        return "agent-loop";
    }

    @Override
    public String description() {
        return "用“调用模型 → 执行工具”的循环驱动 Agent";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ModelCatalog.class, ToolInvoker.class);
    }

    @Override
    public void apply(PluginContext context) {
        AgentLoopSettings settings = context.config().bind(AgentLoopSettings.class);
        context.register(ExtensionPoints.AGENT, new AgentLoop(settings.maxSteps(),
            context.service(ModelCatalog.class), context.service(ToolInvoker.class)));
    }
}
```

#### `BuiltinPlugins`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
package com.pubbge.liharness.plugins;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.plugins.agentloop.AgentLoopPlugin;
import com.pubbge.liharness.plugins.calculator.CalculatorPlugin;
import com.pubbge.liharness.plugins.memorystore.MemoryStorePlugin;
import com.pubbge.liharness.plugins.mock.MockPlugin;
import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
import com.pubbge.liharness.plugins.time.TimePlugin;
import com.pubbge.liharness.plugins.weather.WeatherPlugin;
import java.util.List;

/** 随应用发布的插件。顺序只决定安装顺序，启动顺序由 {@link Plugin#requires()} 决定。 */
public final class BuiltinPlugins {

    private BuiltinPlugins() {
    }

    public static List<Plugin> all() {
        return List.of(
            new MemoryStorePlugin(),
            new MockPlugin(),
            new OpenAiPlugin(),
            new TimePlugin(),
            new CalculatorPlugin(),
            new WeatherPlugin(),
            new AgentLoopPlugin());
    }
}
```

### 9. `server/ModelController`

"测试连接"构造请求时多传一个空的工具列表：

```java
new ChatRequest("", List.of(Message.user("ping")), List.of(), 16)
```

## 前端改动

无。工具卡片和时序图里的工具调用在上一章的前端里已经有了，现在有了数据就会显示出来。

## 验证

### Mock 模型

不配 Key（或者在模型选择器里选 `mock/echo`），在欢迎页点示例，或者输入：

| 输入 | 预期 |
|---|---|
| 现在几点了？ | 调用 `get_time`，然后回答时间 |
| 帮我算一下 (12+8)*3 | 调用 `calculator`，结果 `= 60` |
| 北京天气怎么样？ | 调用 `get_weather` |
| 你好 | 不调用工具，直接回答 |

点开工具卡片能看到参数、结果和耗时。右侧时序图画出每一步，上下文构成里出现了"工具定义"。

用 curl 停用天气插件，再问天气，Mock 不再调用工具：

```bash
curl -s -X PUT http://127.0.0.1:8765/api/plugins/weather \
  -H "Authorization: Bearer dev-token" -H "Content-Type: application/json" -d '{"enabled":false}'
```

### 真实模型

切换到 `deepseek-chat`，问：

- "现在几点了？东京现在几点？"：可能一次回复里调用两次 `get_time`（不同时区）。
- "123.45 乘以 67.8 再除以 9 等于多少？"：调用 `calculator`。
- "用 get_time 查一下火星时区的时间"：工具返回错误，模型看到错误后自己解释或者改用别的时区。

## 常见问题

**DeepSeek 返回 400：`Messages with role 'tool' must be a response to a preceding message with 'tool_calls'`。** 投影出的消息里工具结果和调用没有配对上。检查 `MessageProjection` 的 `pending` 处理。

**模型从来不调用工具。** 检查请求里是否带上了 `tools`（`OpenAiRequests.addTool`），以及工具的 `description` 是否写清楚了什么时候该用。

**工具卡片一直显示"执行中"。** 检查 `ToolCallFinished` 的 `callId` 是否和 `ToolCall.id` 一致。

## 小结

Agent 现在是一个真正的循环了：模型决定调用什么工具，Harness 执行并把结果交回模型，直到模型给出最终回答。工具的错误变成给模型看的信息，投影保证无论回合怎样中断，消息都合法。

还有一个问题：会话存在内存里，重启就没了。→ [第 09 章](09-jsonl-store.md)：把会话保存到磁盘。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[07 会话事件日志与 Agent](07-sessions.md) · 下一章：[09 会话持久化：JSONL 文件](09-jsonl-store.md)
<!-- nav:end -->
