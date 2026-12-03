# 02 流式输出

## 本章目标

上一章要等模型把整段回答生成完才能看到结果，长回答要干等十几秒。这一章让回答**逐字出现**：后端以流式方式调用模型，模型每生成一小段，就立刻转发给前端。

顺便支持"思考过程"：DeepSeek 的推理模型（`deepseek-reasoner`）在回答前会先输出一段思考，界面上把它显示成可以折叠的灰色区域。

做完之后：问一个问题，回答像打字一样一段段出现；如果用的是推理模型，先看到"思考中…"，然后才是正式回答。

## 背景知识

### 模型侧：Chat Completions 的流式响应

请求体里加上 `"stream": true`，服务端就不再等全部生成完，而是用 **SSE（Server-Sent Events）** 格式边生成边返回：

```
data: {"choices":[{"index":0,"delta":{"role":"assistant","content":""}}]}

data: {"choices":[{"index":0,"delta":{"content":"你"}}]}

data: {"choices":[{"index":0,"delta":{"content":"好"}}]}

data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

data: {"choices":[],"usage":{"prompt_tokens":9,"completion_tokens":2}}

data: [DONE]

```

SSE 的格式很简单：每个事件是一行或几行 `字段: 值`，事件之间用一个空行分隔。OpenAI 协议只用了 `data:` 字段。要注意的几点：

- 每个事件里的 `delta` 是**增量**，不是到目前为止的全文。客户端要自己拼接。
- 推理模型的思考过程在 `delta.reasoning_content` 里（这是 DeepSeek 等服务的扩展字段，不是 OpenAI 标准），正式回答在 `delta.content` 里。
- `finish_reason` 出现在倒数第二个事件里：`stop` 表示正常说完，`length` 表示达到了输出长度上限被截断。
- **用量在最后单独一个事件里到达**，而且只有在请求里加了 `"stream_options": {"include_usage": true}` 时才会有。所以不能一看到 `finish_reason` 就认为结束了。
- 最后以 `data: [DONE]` 结束。

### 后端到前端：再转一次 SSE

后端拿到模型的流之后，也用 SSE 推给前端。为什么不用 WebSocket？

| | SSE | WebSocket |
|---|---|---|
| 方向 | 服务端 → 客户端单向 | 双向 |
| 协议 | 普通 HTTP 响应，只是一直不结束 | 需要协议升级，单独的帧格式 |
| 服务端实现 | Spring MVC 的 `SseEmitter`，几行代码 | 需要额外的配置和会话管理 |
| 适合 | 推送进度、流式文本 | 聊天室、游戏这种双方都频繁发消息的场景 |

我们的场景是"前端发一个请求，后端持续推送结果"，正好是 SSE 擅长的。前端要发的东西（提问、停止）用普通的 HTTP 请求就够了。

## 设计

### 拉取式的流：`ChatStream`

模型的流式响应在 Java 里怎么表示？常见的有两种风格：

**推（回调）**：调用方传一个监听器进去，模型每来一段就调用它。

```java
model.stream(messages, new Listener() {
    void onText(String text) { ... }
    void onDone(Usage usage) { ... }
    void onError(Exception e) { ... }
});
```

**拉（迭代）**：调用方拿到一个流对象，自己一次取一段，直到取完。

```java
try (ChatStream stream = model.stream(messages)) {
    Optional<ChatChunk> chunk;
    while ((chunk = stream.next()).isPresent()) {
        ...
    }
}
```

我们选拉取式，原因是：

1. **控制流就是普通的 Java 代码。** `for` 循环、`try`、`return` 都能直接用。推送式要把逻辑拆散到几个回调里，状态要放在成员变量里，出错时谁负责收尾很容易混乱。后面[第 08 章](08-tools.md)的 Agent Loop 要"读完一次模型输出 → 执行工具 → 再调一次模型"，用拉取式写出来就是一个普通的循环。
2. **背压是天然的。** 调用方不调用 `next()`，就不会再从网络读数据。推送式如果消费者慢，生产者要么缓存、要么阻塞。
3. **异常就是异常。** 读取失败时 `next()` 直接抛出 `ChatException`，不需要单独的 `onError`。
4. **取消简单。** 下一章要支持"停止"：关掉底层连接，阻塞中的 `next()` 就会立即返回。

代价是读流必须占用一个线程阻塞等待。对我们这种同一时间只有几个对话的桌面应用来说完全不是问题。

### 片段的类型：`ChatChunk`

流里的每一段是一个 `ChatChunk`，用 **sealed interface** 定义成有限的几种：

| 片段 | 含义 |
|---|---|
| `TextDelta(text)` | 正式回答的一段 |
| `ReasoningDelta(text)` | 思考过程的一段 |
| `Finished(reason, usage)` | 流的最后一个片段：结束原因和用量 |

`sealed` 的意思是"只有这几个实现，不会再有别的"。好处是用 `instanceof` 或 `switch` 处理片段时，编译器知道所有可能性；[第 08 章](08-tools.md)加入工具调用片段 `ToolCallDelta` 时，所有需要处理它的地方一目了然。

**为什么要有单独的 `Finished` 片段，而不是流结束就算完？** 因为"正常说完"和"连接中途断了"在读取端看起来都是"没有更多数据了"。约定**正常结束的流最后一个片段一定是 `Finished`**，收到它才算成功；没收到就结束了，说明出了问题。

### 拼装完整回复：`collect` 与 `ResponseAccumulator`

大多数调用方既要把每一段实时转发出去，最后又需要完整的回复（全部文字、用量）。`ChatStream` 提供一个默认方法 `collect(listener)`：读完整个流，每个片段先交给 listener，同时交给 `ResponseAccumulator` 拼装，最后返回 `ChatResponse`。

### 数据流

```mermaid
sequenceDiagram
    participant UI as 前端
    participant C as ChatController
    participant T as 回合线程
    participant S as OpenAiChatStream
    participant API as 模型服务
    UI->>C: POST /api/chat
    C->>API: 发请求（stream: true）
    API-->>C: 200 + 响应头
    C-->>UI: 200 text/event-stream（连接保持）
    C->>T: 交给回合线程读流
    loop 直到 [DONE]
        API-->>S: data: {...delta...}
        T->>S: next()
        S-->>T: TextDelta
        T-->>UI: event: delta
    end
    T-->>UI: event: done（用量）
```

注意 Controller **在请求线程里先把连接建立起来**，拿到 200 之后再交给另一个线程读流。这样"没配置 Key""Key 错了""连不上服务"这类错误还能以普通的 HTTP 错误响应返回（和上一章一样是 502 + JSON）；而一旦开始推送 SSE，HTTP 状态码已经发出去了，之后的失败只能用一个 `error` 事件告诉前端。

## 跟着写

### 1. `llm` 包

#### `FinishReason`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/FinishReason.java
package com.pubbge.liharness.server.llm;

/** 模型停止输出的原因。 */
public enum FinishReason {
    /** 正常说完。 */
    END_TURN,
    /** 达到输出长度上限，回答被截断。 */
    MAX_TOKENS
}
```

用自己的枚举，不直接用协议里的字符串 `"stop"`、`"length"`：不同服务商的取值不一样（Anthropic 是 `end_turn`、`max_tokens`）。[第 08 章](08-tools.md)会加第三个值 `TOOL_USE`。

#### `ChatChunk`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/ChatChunk.java
package com.pubbge.liharness.server.llm;

/** 响应流中的一个片段。 */
public sealed interface ChatChunk {

    /** 正文的一段。 */
    record TextDelta(String text) implements ChatChunk {
    }

    /** 思考过程的一段，不发回给模型。 */
    record ReasoningDelta(String text) implements ChatChunk {
    }

    /** 流的最后一个片段。 */
    record Finished(FinishReason reason, TokenUsage usage) implements ChatChunk {
    }
}
```

三个片段类型直接写成 sealed interface 的**嵌套 record**。它们只在这个上下文里有意义，嵌套后用 `ChatChunk.TextDelta` 引用，读起来很清楚。嵌套在接口里的 record 自动是 `public static` 的，并且被 `sealed` 自动允许为子类型（同一个文件里的子类型不需要写 `permits`）。

#### `ChatStream`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/ChatStream.java
package com.pubbge.liharness.server.llm;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * 一次模型调用的响应流，按到达顺序逐个拉取片段。
 *
 * <p>非线程安全，只能由一个线程消费。用完必须关闭。
 */
public interface ChatStream extends AutoCloseable {

    /**
     * 下一个片段；流结束时返回 empty。正常结束的流，最后一个片段总是 {@link ChatChunk.Finished}。
     *
     * @throws ChatException 调用失败
     */
    Optional<ChatChunk> next();

    @Override
    void close();

    /** 读完整个流并拼装成完整回复，每个片段先交给 listener。返回前关闭流。 */
    default ChatResponse collect(Consumer<? super ChatChunk> listener) {
        try (this) {
            ResponseAccumulator accumulator = new ResponseAccumulator();
            Optional<ChatChunk> chunk;
            while ((chunk = next()).isPresent()) {
                listener.accept(chunk.get());
                accumulator.add(chunk.get());
            }
            return accumulator.toResponse();
        }
    }
}
```

- 继承 `AutoCloseable`，这样能用 try-with-resources 保证关闭。底层是一个 HTTP 连接，不关就会泄漏。注意重写了 `close()` 去掉了 `throws Exception`，调用方不用处理受检异常。
- `collect` 里的 `try (this)`：Java 9 起 try-with-resources 可以直接用一个已有的变量（必须是 effectively final），`this` 也可以。不管正常结束还是抛异常，流都会被关闭。
- 注释写明"非线程安全，只能由一个线程消费"：流本身有读取位置，多个线程同时 `next()` 没有意义，所以实现里不加锁。

#### `ResponseAccumulator`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/ResponseAccumulator.java
package com.pubbge.liharness.server.llm;

/** 把流片段拼装成 {@link ChatResponse}。 */
final class ResponseAccumulator {

    private final StringBuilder text = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private ChatChunk.Finished finished;

    void add(ChatChunk chunk) {
        if (chunk instanceof ChatChunk.TextDelta delta) {
            text.append(delta.text());
        } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
            reasoning.append(delta.text());
        } else if (chunk instanceof ChatChunk.Finished end) {
            finished = end;
        }
    }

    ChatResponse toResponse() {
        if (finished == null) {
            throw new ChatException("响应流在结束标记之前中断");
        }
        return new ChatResponse(text.toString(), reasoning.toString(), finished.reason(), finished.usage());
    }
}
```

用 `StringBuilder` 拼接，而不是 `String +=`：回答有几百上千个片段，`String` 每次拼接都创建新对象。

这里用到了 Java 17 的 **`instanceof` 模式匹配**：`chunk instanceof ChatChunk.TextDelta delta` 在判断类型的同时声明了变量 `delta`，不用再强制转换。

`toResponse` 在没收到 `Finished` 时抛异常，这就是上面说的"收到结束标记才算成功"。

类和方法都是包内可见（没有 `public`）：它只给 `ChatStream.collect` 用，外面不需要知道它的存在。

#### `ChatResponse`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/ChatResponse.java
package com.pubbge.liharness.server.llm;

/** 一次模型调用拼装完成的回复。 */
public record ChatResponse(String text, String reasoning, FinishReason finishReason, TokenUsage usage) {

    public ChatResponse {
        text = text == null ? "" : text;
        reasoning = reasoning == null ? "" : reasoning;
        usage = usage == null ? TokenUsage.ZERO : usage;
    }
}
```

比上一章多了 `reasoning` 和 `finishReason`。

### 2. `openai` 包

#### `OpenAiRequests`

在 `model` 后面加两个字段：

```diff
--- a/backend/liharness-server/src/main/java/com/pubbge/liharness/server/openai/OpenAiRequests.java
+++ b/backend/liharness-server/src/main/java/com/pubbge/liharness/server/openai/OpenAiRequests.java
@@ -17,6 +17,8 @@
     static String body(String model, List<Message> messages) {
         ObjectNode body = MAPPER.createObjectNode();
         body.put("model", model);
+        body.put("stream", true);
+        body.putObject("stream_options").put("include_usage", true);
         ArrayNode array = body.putArray("messages");
         for (Message message : messages) {
             String role = switch (message.role()) {
```

#### `OpenAiChatStream`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/openai/OpenAiChatStream.java
package com.pubbge.liharness.server.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.server.llm.ChatChunk;
import com.pubbge.liharness.server.llm.ChatException;
import com.pubbge.liharness.server.llm.ChatStream;
import com.pubbge.liharness.server.llm.FinishReason;
import com.pubbge.liharness.server.llm.TokenUsage;
import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * 把 SSE 响应体解析成 {@link ChatChunk}。一个 SSE 事件可能产生多个片段，多出来的先缓存，下次 {@link #next()} 再返回。
 *
 * <p>结束标记 {@link ChatChunk.Finished} 在收到 {@code [DONE]} 或流结束时发出：用量通常在最后一个事件里单独到达，
 * 所以不能一看到 finish_reason 就结束。
 */
final class OpenAiChatStream implements ChatStream {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final BufferedReader body;
    private final Deque<ChatChunk> pending = new ArrayDeque<>();
    private String finishReason;
    private TokenUsage usage = TokenUsage.ZERO;
    private boolean finished;

    OpenAiChatStream(BufferedReader body) {
        this.body = body;
    }

    @Override
    public Optional<ChatChunk> next() {
        while (pending.isEmpty() && !finished) {
            String line = readLine();
            if (line == null) {
                finish();
            } else if (line.startsWith("data:")) {
                String data = line.substring(5).strip();
                if (data.equals("[DONE]")) {
                    finish();
                } else if (!data.isEmpty()) {
                    parse(data);
                }
            }
        }
        return Optional.ofNullable(pending.poll());
    }

    @Override
    public void close() {
        try {
            body.close();
        } catch (IOException e) {
            // 关闭失败不影响结果：连接要么已经断开，要么会被垃圾回收
        }
    }

    private String readLine() {
        try {
            return body.readLine();
        } catch (IOException e) {
            throw new ChatException("读取模型输出时连接中断：" + e.getMessage(), e);
        }
    }

    private void parse(String data) {
        JsonNode event;
        try {
            event = MAPPER.readTree(data);
        } catch (JsonProcessingException e) {
            throw new ChatException("模型返回了无法解析的数据：" + abbreviate(data), e);
        }
        if (event.has("error")) {
            throw new ChatException("模型服务报错：" + event.get("error").path("message").asText(event.get("error").toString()));
        }
        JsonNode usageNode = event.get("usage");
        if (usageNode != null && usageNode.isObject()) {
            usage = new TokenUsage(usageNode.path("prompt_tokens").asLong(), usageNode.path("completion_tokens").asLong());
        }
        JsonNode choice = event.path("choices").path(0);
        if (choice.isMissingNode()) {
            return;
        }
        JsonNode delta = choice.path("delta");
        text(delta, "reasoning_content").ifPresent(t -> pending.add(new ChatChunk.ReasoningDelta(t)));
        text(delta, "content").ifPresent(t -> pending.add(new ChatChunk.TextDelta(t)));
        if (choice.hasNonNull("finish_reason")) {
            finishReason = choice.get("finish_reason").asText();
        }
    }

    private void finish() {
        if (finished) {
            return;
        }
        finished = true;
        if (finishReason == null) {
            throw new ChatException("模型输出在结束之前中断了");
        }
        pending.add(new ChatChunk.Finished("length".equals(finishReason) ? FinishReason.MAX_TOKENS : FinishReason.END_TURN, usage));
    }

    private static Optional<String> text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() || value.asText().isEmpty() ? Optional.empty() : Optional.of(value.asText());
    }

    private static String abbreviate(String text) {
        return text.length() > 200 ? text.substring(0, 200) + "…" : text;
    }
}
```

这是本章最重要的类，把模型返回的 SSE 文本变成 `ChatChunk`。

**`next()` 的循环。** 一个 SSE 事件可能产生零个、一个或多个片段：只有用量的事件产生零个；同时带思考和正文的事件产生两个。所以用一个队列 `pending` 缓存解析出来的片段。`next()` 的逻辑是：队列空了并且还没结束，就继续读下一行、解析、往队列里放；然后从队列取一个返回。

**逐行读取。** `BufferedReader.readLine()` 会阻塞直到读到一整行，这正好对应 SSE"一行一个字段"的格式。只处理 `data:` 开头的行，空行（事件分隔）和其他字段直接跳过。`readLine()` 返回 null 表示连接已经关闭。

**解析一个事件：**

- 先检查 `error` 字段：有些服务在流的中途出错时，会发一个带 `error` 的事件而不是断开连接。
- `usage` 可能在任何事件里出现（通常是最后一个），出现就记下来。
- `choices` 为空数组的事件（比如只带用量的最后一个事件）直接跳过：`path(0)` 返回缺失节点，`isMissingNode()` 为 true。
- 先放思考、再放正文：同一个事件里两者都有时，保持"先思考后回答"的顺序。
- 只记录 `finish_reason`，不在这里结束：用量还没到。

**结束。** 读到 `[DONE]` 或者连接关闭时调用 `finish()`。如果从来没见过 `finish_reason`，说明模型话没说完连接就断了，作为错误抛出。否则放入 `Finished` 片段，`finished = true` 让循环退出。

`text()` 辅助方法把"字段不存在、为 null、为空字符串"三种情况统一处理成 `Optional.empty()`。很多服务在思考阶段会发 `"content": null` 或 `"content": ""`，不过滤的话会产生一堆空片段。

#### `OpenAiChatModel`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/openai/OpenAiChatModel.java
package com.pubbge.liharness.server.openai;

import com.pubbge.liharness.server.llm.ChatException;
import com.pubbge.liharness.server.llm.ChatStream;
import com.pubbge.liharness.server.llm.Message;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

/** 以流式方式调用 OpenAI 兼容的 Chat Completions 接口。线程安全。 */
@Component
public class OpenAiChatModel {

    /** 等待响应头的上限。慢模型生成第一个字之前可能要想很久，所以留得比较宽。 */
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);

    private final OpenAiProperties properties;
    private final HttpClient http;

    public OpenAiChatModel(OpenAiProperties properties) {
        this.properties = properties;
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    }

    /**
     * 发起一次调用并返回响应流。连接建立失败时直接抛出，建立之后的失败从流中抛出。
     *
     * @throws ChatException 没有配置 API Key、连接失败或服务端返回错误
     */
    public ChatStream stream(List<Message> messages) {
        String apiKey = properties.apiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new ChatException("没有配置 API Key：设置环境变量 DEEPSEEK_API_KEY 后重新启动");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.baseUrl() + "/chat/completions"))
            .timeout(RESPONSE_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .header("Authorization", "Bearer " + apiKey)
            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(properties.model(), messages)))
            .build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException e) {
            throw new ChatException("等待模型响应超时", e);
        } catch (IOException e) {
            throw new ChatException("无法连接模型服务：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChatException("调用被中断", e);
        }
        if (response.statusCode() != 200) {
            throw new ChatException("模型服务返回 HTTP " + response.statusCode() + "：" + readAll(response.body()));
        }
        return new OpenAiChatStream(new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8)));
    }

    private static String readAll(InputStream body) {
        try (body) {
            String text = new String(body.readNBytes(64 * 1024), StandardCharsets.UTF_8).strip();
            return text.length() > 200 ? text.substring(0, 200) + "…" : text;
        } catch (IOException e) {
            return "";
        }
    }
}
```

和上一章相比：

- 方法改名为 `stream`，返回 `ChatStream`。
- 请求头加上 `Accept: text/event-stream`。
- 响应体处理器从 `ofString()` 换成 **`ofInputStream()`**。`ofString()` 会等整个响应体读完才返回，那就又变回非流式了。`ofInputStream()` 在收到响应头时就返回，响应体留给我们慢慢读。
- 因此 `timeout` 的含义变成了"**等待响应头**的上限"，注释也相应改了。流开始之后两段数据之间可以间隔多久，下一章用"空闲超时"处理。
- 状态码不是 200 时，错误说明在响应体里，用 `readAll` 读出来（最多读 64KB，防止对方返回一个巨大的页面）再关闭。

### 3. 线程池：`ServerConfiguration`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/ServerConfiguration.java
package com.pubbge.liharness.server;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 进程内共用的基础设施。 */
@Configuration(proxyBeanMethods = false)
class ServerConfiguration {

    /** 父进程检查等定时任务共用的线程。 */
    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService scheduler() {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "liharness-scheduler");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** 执行模型调用的线程：守护线程，带编号便于在日志和线程转储中辨认。 */
    @Bean(destroyMethod = "shutdownNow")
    ExecutorService turnExecutor() {
        AtomicInteger counter = new AtomicInteger();
        return Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "liharness-turn-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }
}
```

读流要在单独的线程上进行：Spring MVC 的请求线程（Tomcat 线程池里的线程）应该尽快返回，不能被一个可能持续几分钟的回答占住。

用 `newCachedThreadPool`：有任务时创建线程，空闲 60 秒的线程自动回收。同时进行的对话很少，不需要限制线程数。

线程工厂做了两件事：

- **守护线程**（`setDaemon(true)`）：JVM 退出时不用等它们结束。
- **带编号的名字** `liharness-turn-N`：出问题时看日志或线程转储（`jstack`），一眼就能认出是哪类线程。默认名字 `pool-3-thread-7` 什么也看不出来。

`destroyMethod = "shutdownNow"`：Spring 关闭时中断这些线程。

### 4. `ChatController`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ChatController.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.server.llm.ChatChunk;
import com.pubbge.liharness.server.llm.ChatException;
import com.pubbge.liharness.server.llm.ChatResponse;
import com.pubbge.liharness.server.llm.ChatStream;
import com.pubbge.liharness.server.llm.FinishReason;
import com.pubbge.liharness.server.llm.Message;
import com.pubbge.liharness.server.llm.TokenUsage;
import com.pubbge.liharness.server.openai.OpenAiChatModel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 把前端传来的整段对话发给模型，以 SSE 逐段推回回答。后端不保存对话。
 *
 * <p>事件：{@code delta} 正文片段，{@code reasoning} 思考过程片段，{@code done} 结束（带用量），{@code error} 失败。
 */
@RestController
class ChatController {

    private final OpenAiChatModel model;
    private final ExecutorService executor;

    ChatController(OpenAiChatModel model, ExecutorService turnExecutor) {
        this.model = model;
        this.executor = turnExecutor;
    }

    /**
     * 对话为空或最后一条不是用户消息返回 400；连接模型失败返回 502。连接成功之后的失败以 error 事件推送。
     */
    @PostMapping("/api/chat")
    SseEmitter chat(@RequestBody Conversation request) {
        ChatStream stream = model.stream(toMessages(request));
        SseEmitter emitter = new SseEmitter(0L);
        executor.execute(() -> forward(stream, emitter));
        return emitter;
    }

    /** 在回合线程上读完模型的流，逐段发给前端。前端断开时发送失败，流随之关闭。 */
    private static void forward(ChatStream stream, SseEmitter emitter) {
        try {
            ChatResponse response = stream.collect(chunk -> {
                if (chunk instanceof ChatChunk.TextDelta delta) {
                    send(emitter, "delta", Map.of("text", delta.text()));
                } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
                    send(emitter, "reasoning", Map.of("text", delta.text()));
                }
            });
            send(emitter, "done", new Done(response.finishReason(), response.usage()));
            emitter.complete();
        } catch (ChatException e) {
            try {
                send(emitter, "error", Map.of("message", e.getMessage()));
                emitter.complete();
            } catch (UncheckedIOException ignored) {
                emitter.completeWithError(e);
            }
        } catch (UncheckedIOException e) {
            emitter.completeWithError(e);
        }
    }

    private static void send(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<Message> toMessages(Conversation request) {
        List<Line> lines = request.messages() == null ? List.of() : request.messages();
        if (lines.isEmpty() || !"user".equals(lines.get(lines.size() - 1).role())) {
            throw new BadRequestException("对话的最后一条必须是用户消息");
        }
        List<Message> messages = new ArrayList<>(lines.size());
        for (Line line : lines) {
            messages.add(switch (line.role() == null ? "" : line.role()) {
                case "user" -> Message.user(line.text());
                case "assistant" -> Message.assistant(line.text());
                default -> throw new BadRequestException("未知的角色：" + line.role());
            });
        }
        return messages;
    }

    /** 一条消息，role 为 user 或 assistant。 */
    record Line(String role, String text) {
    }

    record Conversation(List<Line> messages) {
    }

    record Done(FinishReason finishReason, TokenUsage usage) {
    }
}
```

**构造器参数名 `turnExecutor`。** 容器里现在有两个线程池类型的 bean（`ScheduledExecutorService` 也是 `ExecutorService` 的子类型），Spring 按参数名匹配 bean 名，选中 `turnExecutor`。

**`SseEmitter(0L)`**：超时设为 0 表示不超时。默认超时是 30 秒左右（取决于 Tomcat 配置），长回答会被截断。

**`chat()` 方法的顺序。** 先校验请求、建立到模型的连接，都成功了才创建 `SseEmitter`、把读流交给线程池、返回 emitter。前面任何一步抛异常，都会被 `ApiExceptionHandler` 转成普通的错误响应。

**`forward()` 在回合线程里执行**：用 `collect` 读完整个流，正文和思考各自转成一个事件；结束后发 `done` 事件，带上结束原因和用量。

**前端中途断开怎么办？** 这时 `emitter.send` 会抛 `IOException`。我们把它包成 `UncheckedIOException` 抛出——这样它能穿过 `collect` 的 lambda（lambda 里不能抛受检异常）——`collect` 的 try-with-resources 随即关闭流，也就关闭了到模型服务的连接，不再浪费 token。

**两类异常分开处理：**

- `ChatException`：模型那边出错，前端还连着，发一个 `error` 事件告诉它，然后正常结束响应。如果连 `error` 事件都发不出去，说明前端也断了。
- `UncheckedIOException`：前端断开，没什么可发的，用 `completeWithError` 结束。

### 5. `application.yaml`

不用改。

## 前端改动

`desktop/src/api/sse.ts`（新文件）：把响应体的字节流还原成一条条 SSE 事件。浏览器自带的 `EventSource` 只能发 GET、不能加请求头，我们要 POST 发对话、还要带令牌，所以自己解析。

```ts
// desktop/src/api/sse.ts
/** 一条解析好的 SSE 事件：event 是事件名，data 是原始字符串（通常是 JSON） */
export type SseMessage = { event: string; data: string };

/**
 * 把响应体的字节流还原成一条条 SSE 事件。
 *
 * 为什么不用浏览器自带的 EventSource？它只能发 GET、不能加请求头，
 * 而我们要 POST 发问题、还要带令牌，所以自己解析。
 *
 * SSE 的格式：每个事件由若干行组成，事件之间用一个空行分隔。
 *   event: delta
 *   data: {"text":"你"}
 *   （空行）
 */
export async function readSse(response: Response, onMessage: (m: SseMessage) => void): Promise<void> {
  if (!response.body) throw new Error("响应没有内容");
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  // 网络传来的数据块是任意切分的：一块里可能有半个事件，也可能有好几个事件。
  // 所以先攒在 buffer 里，遇到空行才算凑齐了一个完整事件。
  let buffer = "";

  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    // stream: true：一个汉字是 3 个字节，可能被切在两个数据块里；
    // 解码器会把残缺的字节留到下一次，而不是解成乱码。
    buffer += decoder.decode(value, { stream: true });
    buffer = buffer.replace(/\r\n/g, "\n"); // 统一换行符

    let boundary: number;
    while ((boundary = buffer.indexOf("\n\n")) >= 0) {
      const block = buffer.slice(0, boundary); // 一个完整事件
      buffer = buffer.slice(boundary + 2); // 剩下的留着继续攒

      let event = "message"; // SSE 标准：没写 event 时默认叫 message
      const data: string[] = [];
      for (const line of block.split("\n")) {
        if (line.startsWith(":")) continue; // 冒号开头是注释，常用作心跳
        if (line.startsWith("event:")) event = line.slice(6).trim();
        else if (line.startsWith("data:")) data.push(line.slice(5).replace(/^ /, ""));
      }
      // 一个事件可以有多行 data:，按标准用换行拼起来
      if (data.length > 0) onMessage({ event, data: data.join("\n") });
    }
  }
}
```

`desktop/src/api/types.ts`：`ChatReply` 换成 `ChatEvent`。

```ts
// desktop/src/api/types.ts
/** 前后端共用的数据类型。 */

/** 后端连接信息，对应 Rust 的 BackendInfo */
export type BackendInfo = { baseUrl: string; token: string; pid: number };

/** 后端状态，对应 Rust 的 BackendStatus 枚举 */
export type BackendStatus =
  | { state: "starting" }
  | { state: "ready"; info: BackendInfo }
  | { state: "failed"; error: string }
  | { state: "stopped" };

export type TokenUsage = { input: number; output: number };

/** 发给后端的一条消息 */
export type ChatLine = { role: "user" | "assistant"; text: string };

export type FinishReason = "END_TURN" | "MAX_TOKENS";

/** POST /api/chat 推送的事件 */
export type ChatEvent =
  | { type: "delta"; text: string }
  | { type: "reasoning"; text: string }
  | { type: "done"; finishReason: FinishReason; usage: TokenUsage }
  | { type: "error"; message: string };
```

`desktop/src/api/client.ts`：`chat()` 改成逐个事件回调。注意请求头 `Accept` 同时声明了 `text/event-stream` 和 `application/json`：成功时后端返回 SSE，失败时返回 JSON。如果只声明 `text/event-stream`，Spring 无法用 JSON 写错误响应，会变成 500。

```ts
// desktop/src/api/client.ts
import { invoke } from "@tauri-apps/api/core";
// 注意：fetch 从 Tauri HTTP 插件导入，不是浏览器自带的那个。
// 请求由 Rust 进程发出，不涉及浏览器跨域，后端不需要开放 CORS；
// 能访问哪些地址由 capabilities/default.json 里的白名单决定（只允许 127.0.0.1）。
import { fetch } from "@tauri-apps/plugin-http";
import { readSse } from "./sse";
import type { BackendInfo, BackendStatus, ChatEvent, ChatLine } from "./types";

/** 向 Rust 查询后端的地址和令牌 */
async function backend(): Promise<BackendInfo> {
  const status = await invoke<BackendStatus>("backend_status");
  if (status.state !== "ready") throw new Error("后端尚未就绪");
  return status.info;
}

/** 所有后端请求的唯一入口：自动拼地址、自动带令牌 */
export async function apiFetch(path: string, init: RequestInit = {}): Promise<Response> {
  const { baseUrl, token } = await backend();
  const headers = new Headers(init.headers);
  headers.set("Authorization", `Bearer ${token}`);
  return fetch(baseUrl + path, { ...init, headers });
}

/** 从错误响应里取出后端给的说明（响应体是 {"message": "..."}），取不到时用状态码兜底 */
export async function errorMessage(res: Response): Promise<string> {
  try {
    const body = (await res.json()) as { message?: string };
    if (body.message) return body.message;
  } catch {
    // 响应体不是 JSON
  }
  return `请求失败：HTTP ${res.status}`;
}

/** 发请求并解析 JSON；失败时抛出带后端说明的错误。204 返回 undefined */
export async function call<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await apiFetch(path, init);
  if (!res.ok) throw new Error(await errorMessage(res));
  const text = res.status === 204 ? "" : await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

export const json = (method: string, data?: unknown): RequestInit => ({
  method,
  headers: { "Content-Type": "application/json" },
  body: data === undefined ? undefined : JSON.stringify(data),
});

/**
 * 把整段对话发给后端，模型的回答以事件形式逐段交给 onEvent，流结束时 resolve。
 * 连接模型失败时后端直接返回错误响应，这里抛出带后端说明的错误。
 */
export async function chat(messages: ChatLine[], onEvent: (e: ChatEvent) => void): Promise<void> {
  const res = await apiFetch("/api/chat", {
    ...json("POST", { messages }),
    // 失败时后端返回 JSON，两种都要声明可以接受
    headers: { "Content-Type": "application/json", Accept: "text/event-stream, application/json" },
  });
  if (!res.ok) throw new Error(await errorMessage(res));
  await readSse(res, (m) => onEvent({ ...JSON.parse(m.data), type: m.event } as ChatEvent));
}
```

`desktop/src/Chat.tsx`：收到 `delta` 就追加文字，收到 `reasoning` 就追加思考过程；输出时显示光标；回答被截断时显示提示。

```tsx
// desktop/src/Chat.tsx
import { useEffect, useRef, useState } from "react";
import { chat } from "./api/client";
import type { ChatEvent, ChatLine, TokenUsage } from "./api/types";
import { Composer } from "./components/Composer";
import { Logo } from "./components/Icon";
import { Markdown } from "./components/Markdown";

/** 界面上的一条消息。streaming：模型还在输出；notice：回答被截断等提示；error：这次调用失败的原因 */
type Item = {
  role: "user" | "assistant";
  text: string;
  reasoning?: string;
  streaming?: boolean;
  notice?: string;
  error?: string;
  usage?: TokenUsage;
};

/** 主区域：对话和输入框。对话只保存在前端，每次把完整的历史发给后端 */
export function Chat() {
  const [items, setItems] = useState<Item[]>([]);
  const bottomRef = useRef<HTMLDivElement>(null);
  const busy = items.some((i) => i.streaming);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: "end" });
  }, [items]);

  /** 修改最后一条（正在输出的助手消息） */
  function updateLast(change: (item: Item) => Item) {
    setItems((prev) => [...prev.slice(0, -1), change(prev[prev.length - 1])]);
  }

  function apply(e: ChatEvent) {
    switch (e.type) {
      case "delta":
        return updateLast((i) => ({ ...i, text: i.text + e.text }));
      case "reasoning":
        return updateLast((i) => ({ ...i, reasoning: (i.reasoning ?? "") + e.text }));
      case "done":
        return updateLast((i) => ({
          ...i,
          streaming: false,
          usage: e.usage,
          notice: e.finishReason === "MAX_TOKENS" ? "回答达到输出长度上限被截断了" : undefined,
        }));
      case "error":
        return updateLast((i) => ({ ...i, streaming: false, error: e.message }));
    }
  }

  async function send(text: string) {
    // 失败的回答不发给模型
    const history: ChatLine[] = items.filter((i) => !i.error).map((i) => ({ role: i.role, text: i.text }));
    history.push({ role: "user", text });
    setItems((prev) => [...prev, { role: "user", text }, { role: "assistant", text: "", streaming: true }]);
    try {
      await chat(history, apply);
      // 流意外结束、没有收到 done 时也要结束输出状态
      updateLast((i) => (i.streaming ? { ...i, streaming: false, error: i.error ?? "连接意外断开" } : i));
    } catch (e) {
      updateLast((i) => ({ ...i, streaming: false, error: e instanceof Error ? e.message : String(e) }));
    }
  }

  return (
    <main className="main">
      <header className="main-header">
        <h2 className="main-title">新对话</h2>
      </header>

      <div className="main-scroll">
        {items.length === 0 ? (
          <div className="welcome">
            <Logo size={44} />
            <h1>和你的 Harness 说点什么</h1>
          </div>
        ) : (
          <div className="messages">
            {items.map((item, i) =>
              item.role === "user" ? (
                <div key={i} className="msg-user">
                  <div className="bubble">{item.text}</div>
                </div>
              ) : (
                <AssistantMessage key={i} item={item} />
              ),
            )}
            <div ref={bottomRef} />
          </div>
        )}
      </div>

      <div className="composer-wrap">
        <Composer busy={busy} onSend={(t) => void send(t)} />
        <p className="composer-foot">内容由 AI 生成，请仔细甄别</p>
      </div>
    </main>
  );
}

function AssistantMessage({ item }: { item: Item }) {
  const empty = item.streaming && !item.text && !item.reasoning;
  return (
    <div className={`msg-assistant${item.error ? " error" : ""}`}>
      <div className="avatar">
        <Logo size={26} />
      </div>
      <div className="msg-body">
        {empty && (
          <div className="thinking">
            <span />
            <span />
            <span />
          </div>
        )}
        {item.reasoning && <Reasoning text={item.reasoning} streaming={item.streaming === true && !item.text} />}
        {item.text && <Markdown text={item.text} />}
        {item.streaming && !empty && <span className="cursor" />}
        {item.notice && <div className="notice warn">⚠️ {item.notice}</div>}
        {item.error && <div className="msg-error">{item.error}</div>}
        {item.usage && (
          <div className="msg-actions">
            <span className="meta">
              输入 {item.usage.input} / 输出 {item.usage.output} tokens
            </span>
          </div>
        )}
      </div>
    </div>
  );
}

/** 思考过程：输出时展开，结束后折叠，点击可以展开 */
function Reasoning({ text, streaming }: { text: string; streaming: boolean }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="reasoning">
      <button type="button" onClick={() => setOpen(!open)}>
        {streaming ? "思考中…" : "思考过程"} <span className="caret">{open || streaming ? "▾" : "▸"}</span>
      </button>
      {(open || streaming) && <div className="reasoning-text">{text}</div>}
    </div>
  );
}
```

## 验证

### curl

```bash
./mvnw -q package -DskipTests
export DEEPSEEK_API_KEY=sk-你的Key
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev
```

```bash
curl -N http://127.0.0.1:8765/api/chat \
  -H "Authorization: Bearer dev-token" \
  -H "Accept: text/event-stream, application/json" \
  -H "Content-Type: application/json" \
  -d '{"messages":[{"role":"user","text":"用三句话介绍一下你自己"}]}'
```

`-N` 关闭 curl 的输出缓冲，能看到事件一个个出现：

```
event:delta
data:{"text":"我是"}

event:delta
data:{"text":"DeepSeek"}
...
event:done
data:{"finishReason":"END_TURN","usage":{"input":12,"output":58}}
```

想看思考过程，可以临时把 `application.yaml` 里的 `model` 改成 `deepseek-reasoner`，会先出现一串 `event:reasoning`。

### 桌面应用

1. 问一个需要长回答的问题（比如"详细解释一下 TCP 三次握手"），回答逐字出现，末尾有闪烁的光标。
2. 换成 `deepseek-reasoner` 后再问，先看到"思考中…"和展开的思考内容，正式回答开始后思考区折叠，点击可以再展开。
3. 回答过程中关掉窗口重新打开，后端日志里没有异常堆积。

## 常见问题

**回答还是一次性出现。** 检查请求体里是否有 `"stream": true`，以及是否把 `ofString()` 换成了 `ofInputStream()`。

**没有用量，显示 0 tokens。** 请求里缺了 `stream_options.include_usage`。有些兼容服务不支持这个参数，会一直返回 0。

**前端收到 500 而不是具体的错误说明。** 前端请求头 `Accept` 里漏了 `application/json`。

## 小结

回答现在是流式的了。核心是拉取式的 `ChatStream`：模型的流被包装成一个可以逐个 `next()` 的对象，调用方用普通的循环处理。

还剩下的问题：

- 现在所有代码都在 `liharness-server` 里，`OpenAiChatModel` 是写死的，没有 Key 就什么也做不了。→ [第 03 章](03-model-interface.md)：拆出模块和模型接口，加一个不联网的 Mock 模型。
- 回答到一半想停下来，只能关窗口；错误信息也没有分类。→ [第 04 章](04-cancel-and-errors.md)：取消与错误处理。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[01 直接调用模型](01-call-model.md) · 下一章：[03 拆分模块：模型接口与 Mock 模型](03-model-interface.md)
<!-- nav:end -->
