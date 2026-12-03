# 04 取消与错误处理

## 本章目标

两个问题：

1. **回答到一半想停下来。** 模型开始长篇大论，或者发现问题问错了，要能点"停止"立即结束，并且**不再继续消耗 token**。
2. **出错时说清楚是什么错、该怎么办。** "Key 错了"要去改设置，"被限流了"等一会儿再试就好，"连不上"可能是网络问题。前端要能区分它们。另外，模型输出到一半突然卡住不动时，不能让用户永远等下去。

做完之后：回答过程中点停止按钮，输出立即停住，显示"已停止"；Key 填错时提示"API Key 无效或没有权限"；网络不通时提示"无法连接模型服务（可以稍后重试）"。

## 设计

### 取消：协作式取消令牌

Java 里"让另一个线程停下来"有几种办法：

| 办法 | 问题 |
|---|---|
| `Thread.stop()` | 早已废弃，会在任意位置打断线程，破坏数据一致性 |
| `Thread.interrupt()` | 只对 `sleep`、`wait` 等少数阻塞操作有效；**对阻塞在 Socket 读取上的线程无效**；而且中断标志很容易被中间的代码吞掉 |
| `Future.cancel(true)` | 底层还是 interrupt，同样的问题 |
| **取消令牌** | 发起方把令牌标记为"已取消"；执行方在合适的位置检查它，或者登记一个回调在取消时关闭连接 |

我们用取消令牌（.NET 的 `CancellationToken`、Go 的 `context.Context` 都是同样的思路）。它是**协作式**的：令牌本身不会强行停止任何东西，执行方要配合。配合的方式有两种：

- **检查点**：在每一步开始前调用 `throwIfCancelled()`，已取消就抛 `CancelledException`。
- **回调**：对于阻塞操作（等待 HTTP 响应、读取 Socket），检查点没用——线程卡在里面出不来。这时登记一个回调：`cancel.onCancel(() -> 关闭连接)`。取消时回调关闭连接，阻塞的读取立刻抛出 `IOException`，执行方发现令牌已取消，就把它转成 `CancelledException`。

```mermaid
sequenceDiagram
    participant UI as 前端
    participant C as ChatController
    participant T as 回合线程
    participant S as OpenAiChatStream
    T->>S: next()（阻塞在 readLine）
    UI->>C: DELETE /api/turns/{id}
    C->>C: token.cancel()
    C->>S: 回调：关闭连接
    S-->>T: readLine 抛 IOException
    T->>T: 令牌已取消 → CancelledException
    T-->>UI: event: cancelled
```

令牌还支持**父子关系**：`child()` 创建一个子令牌，父令牌取消时子令牌跟着取消，反过来不会。现在用不上，[第 15 章](15-agents.md)一个 Agent 把任务委派给另一个 Agent 时会用到。

**为什么取消是一个异常，而不是返回一个特殊值？** 取消可能发生在调用链很深的地方（读流、执行工具、等待审批……），用异常可以一路穿透到最外层，中间的代码不需要逐层判断。`CancelledException` 构造时关闭了堆栈收集（`super(message, null, false, false)` 的最后一个参数），因为它是正常的控制流，不是错误，收集堆栈是白白的开销。

### 回合 id

前端怎么告诉后端"停止**这一次**回答"？每次调用分配一个回合 id，作为第一个事件 `started` 推给前端；前端点停止时调用 `DELETE /api/turns/{turnId}`。

这改变了上一章的一个设计：上一章在请求线程里先连接模型，连接失败直接返回 502。现在连接也放到回合线程里做，**只要通过了参数校验，就一定返回 SSE**，第一个事件就是 `started`。这样等待模型响应头的那段时间（推理模型可能要思考几十秒才开始输出）也能取消。连接失败变成一个 `error` 事件。

### 错误分类：`ChatException.Kind`

| 分类 | 来源 | 可以重试 |
|---|---|---|
| `AUTHENTICATION` | HTTP 401、403 | 否：Key 不对，重试多少次都一样 |
| `RATE_LIMITED` | HTTP 429 | 是：等一会儿就好 |
| `NETWORK` | 连接失败、读取中断 | 是 |
| `TIMEOUT` | 等待响应超时、流中途长时间无数据 | 是 |
| `SERVER` | HTTP 5xx、流中途的 error 事件 | 是 |
| `BAD_REQUEST` | 其他 4xx，比如参数错误、上下文超长 | 否 |
| `PROTOCOL` | 响应格式不对 | 否 |

"能否重试"是分类的一个属性（`kind.retryable()`），写在枚举里而不是散落在各处的判断里。现在前端只是在可重试的错误后面加一句"可以稍后重试"；以后要做自动重试时，只需要看这个属性。

### 空闲超时：`IdleWatch`

上一章说过，`HttpRequest.timeout` 只管"等响应头"。流开始之后，如果服务端出了问题，连接没断但再也不发数据，`readLine()` 会**永远**阻塞。

解决办法是空闲超时：每读到一行数据就把截止时间往后推；超过截止时间还没有新数据，就关闭连接。

实现上有个选择：每个流起一个定时器，还是所有流共用一个后台线程？我们用后者：`IdleWatch` 有一个后台线程，每秒检查一次所有被监视的流。同时进行的流很少，每秒检查一次的开销可以忽略；而为每个流创建定时任务、读到数据时取消再重建，开销反而更大。

空闲超时取 120 秒：推理模型在思考阶段可能很久不输出正文，但 DeepSeek 等服务会持续发送思考内容或者心跳注释行，正常情况下两行之间不会超过这个时间。

## 跟着写

### 1. `api`：取消

#### `kernel/Registration`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/Registration.java
package com.pubbge.liharness.kernel;

/**
 * 一次注册的句柄，关闭即撤销这次注册。重复关闭无效果。
 *
 * <p>通过 {@link PluginContext} 得到的句柄已记入插件作用域，插件停用时会统一撤销，插件通常不需要自己关闭。
 */
@FunctionalInterface
public interface Registration extends AutoCloseable {

    @Override
    void close();
}
```

"一次注册的句柄，关闭即撤销"。`onCancel` 返回它，调用方用完（流正常结束）就关闭它，把回调从令牌上摘掉。这个小接口下一章会被大量使用：插件注册的每一样东西都返回一个 `Registration`。

它继承 `AutoCloseable` 并重写 `close()` 去掉了 `throws Exception`，同时标了 `@FunctionalInterface`，可以直接用 lambda 创建：`return () -> callbacks.remove(callback);`。

#### `cancel/CancellationToken`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/cancel/CancellationToken.java
package com.pubbge.liharness.cancel;

import com.pubbge.liharness.kernel.Registration;
import java.util.ArrayList;
import java.util.List;

/**
 * 协作式取消令牌。发起方调用 {@link #cancel()}，执行方在阻塞点之前检查，或注册回调来中断阻塞操作。
 *
 * <p>线程安全。取消不可撤回；令牌已取消时注册的回调会在当前线程立即执行。
 */
public final class CancellationToken {

    /** 永远不会被取消的令牌，给不需要取消的调用使用。 */
    public static final CancellationToken NONE = new CancellationToken(false);

    private final boolean cancellable;
    private final List<Runnable> callbacks = new ArrayList<>();
    private boolean cancelled;

    public CancellationToken() {
        this(true);
    }

    private CancellationToken(boolean cancellable) {
        this.cancellable = cancellable;
    }

    /** 取消，并按注册顺序执行回调。重复调用无效果。 */
    public void cancel() {
        if (!cancellable) {
            throw new UnsupportedOperationException("NONE 令牌不能取消");
        }
        List<Runnable> toRun;
        synchronized (this) {
            if (cancelled) {
                return;
            }
            cancelled = true;
            toRun = List.copyOf(callbacks);
            callbacks.clear();
        }
        toRun.forEach(Runnable::run);
    }

    public synchronized boolean isCancelled() {
        return cancelled;
    }

    /** @throws CancelledException 令牌已取消 */
    public void throwIfCancelled() {
        if (isCancelled()) {
            throw new CancelledException();
        }
    }

    /** 注册取消回调，常用于关闭阻塞中的连接。回调应当快速返回且不抛异常。 */
    public Registration onCancel(Runnable callback) {
        synchronized (this) {
            if (!cancelled) {
                callbacks.add(callback);
                return () -> {
                    synchronized (this) {
                        callbacks.remove(callback);
                    }
                };
            }
        }
        callback.run();
        return () -> { };
    }

    /** 创建一个子令牌：本令牌取消时子令牌随之取消，子令牌单独取消不影响本令牌。 */
    public CancellationToken child() {
        CancellationToken child = new CancellationToken();
        if (cancellable) {
            onCancel(child::cancel);
        }
        return child;
    }
}
```

**线程安全的写法。** `cancel()` 在锁内把状态改为已取消、取出回调列表，**在锁外执行回调**。如果在锁内执行回调，而回调又调用了令牌的方法（或者需要另一个线程持有的锁），就可能死锁。

**`onCancel` 的竞态。** 如果登记回调的时候令牌已经被取消了怎么办？回调列表已经被执行过、清空了，新登记的回调永远不会被执行。所以这里检查：已取消就在当前线程立即执行回调。这样调用方不用关心先后顺序。

**`NONE`**：一个永远不会被取消的令牌，给不需要取消的调用使用（[第 06 章](06-settings.md)的"测试连接"）。对它调用 `cancel()` 直接抛异常：它是全局共享的，被谁取消了会影响所有人。

#### `cancel/CancelledException`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/cancel/CancelledException.java
package com.pubbge.liharness.cancel;

/** 操作因 {@link CancellationToken} 被取消而中止。这是正常的控制流，不是错误，不需要记录堆栈。 */
public final class CancelledException extends RuntimeException {

    public CancelledException() {
        super("已取消", null, false, false);
    }
}
```

### 2. `api`：错误分类与接口变化

#### `llm/ChatException`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ChatException.java
package com.pubbge.liharness.llm;

/** 模型调用失败。{@link Kind} 决定是否值得重试以及如何向用户解释。 */
public final class ChatException extends RuntimeException {

    public enum Kind {
        /** API Key 无效或无权限。 */
        AUTHENTICATION(false),
        /** 被限流或额度不足。 */
        RATE_LIMITED(true),
        /** 连接失败或连接中断。 */
        NETWORK(true),
        /** 等待响应超时。 */
        TIMEOUT(true),
        /** 服务端 5xx。 */
        SERVER(true),
        /** 请求被服务端拒绝，例如参数错误、上下文超长。 */
        BAD_REQUEST(false),
        /** 响应不符合协议。 */
        PROTOCOL(false);

        private final boolean retryable;

        Kind(boolean retryable) {
            this.retryable = retryable;
        }

        public boolean retryable() {
            return retryable;
        }
    }

    private final Kind kind;

    public ChatException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public ChatException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
```

构造器现在必须传分类，强迫每个抛出的地方想清楚这是什么错误。

#### `llm/ChatModel`

`stream` 多了一个参数：

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ChatModel.java
package com.pubbge.liharness.llm;

import com.pubbge.liharness.cancel.CancellationToken;

/** 绑定到某个具体模型的对话接口。实现应当是线程安全的，可以并发发起多次调用。 */
public interface ChatModel {

    /**
     * 发起一次调用并返回响应流。连接建立失败时直接抛出，建立之后的失败从流中抛出。
     *
     * @throws ChatException 调用失败
     */
    ChatStream stream(ChatRequest request, CancellationToken cancel);
}
```

**为什么取消令牌是一个参数，而不是 `ChatStream` 上的 `cancel()` 方法？** 取消可能发生在流创建之前（等待响应头的时候），那时还没有流对象。而且同一个令牌会贯穿整个回合：调用模型、执行工具、等待审批都用它，一处取消，处处生效。

#### `llm/ChatStream`

只改了注释，说明取消时 `next()` 的行为：

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ChatStream.java
package com.pubbge.liharness.llm;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * 一次模型调用的响应流，按到达顺序逐个拉取片段。
 *
 * <p>非线程安全，只能由一个线程消费。用完必须关闭；调用方的取消令牌被取消时，
 * 阻塞中的 {@link #next()} 会抛出 {@link com.pubbge.liharness.cancel.CancelledException}。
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

#### `llm/ResponseAccumulator`

```java
throw new ChatException(ChatException.Kind.PROTOCOL, "响应流在结束标记之前中断");
```

### 3. `plugins`：OpenAI

#### `OpenAiErrors`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiErrors.java
package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.llm.ChatException;

/** 把 HTTP 错误响应转成 {@link ChatException}，消息里保留服务端给出的原因。 */
final class OpenAiErrors {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpenAiErrors() {
    }

    static ChatException fromResponse(int status, String body) {
        String detail = detail(body);
        if (status == 401 || status == 403) {
            return new ChatException(ChatException.Kind.AUTHENTICATION, "API Key 无效或没有权限（HTTP " + status + "）" + detail);
        }
        if (status == 429) {
            return new ChatException(ChatException.Kind.RATE_LIMITED, "请求太频繁或额度不足（HTTP 429）" + detail);
        }
        if (status >= 500) {
            return new ChatException(ChatException.Kind.SERVER, "模型服务出错（HTTP " + status + "）" + detail);
        }
        return new ChatException(ChatException.Kind.BAD_REQUEST, "请求被模型服务拒绝（HTTP " + status + "）" + detail);
    }

    private static String detail(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode node = MAPPER.readTree(body);
            String message = node.path("error").path("message").asText(node.path("message").asText(""));
            if (!message.isEmpty()) {
                return "：" + message;
            }
        } catch (Exception e) {
            // 不是 JSON，直接截取原文
        }
        String text = body.strip();
        return "：" + (text.length() > 200 ? text.substring(0, 200) + "…" : text);
    }
}
```

按状态码分类，并且从响应体里提取服务端的说明。OpenAI 协议的错误格式是 `{"error": {"message": "..."}}`，有些兼容服务直接是 `{"message": "..."}`，两种都试。`path().asText(默认值)` 的链式写法在字段不存在时返回默认值，不会抛异常。都不是 JSON 时退而截取原文。

#### `IdleWatch`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/IdleWatch.java
package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.kernel.Registration;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 检测长时间没有数据的连接。每个被监视的流登记一个截止时间，每次读到数据就往后推；
 * 后台线程每秒检查一次，超时的执行登记的动作（通常是关闭连接）。所有流共用一个后台线程。
 */
final class IdleWatch implements AutoCloseable {

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "liharness-openai-idle");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<Watched, Boolean> watched = new ConcurrentHashMap<>();

    IdleWatch() {
        scheduler.scheduleWithFixedDelay(this::check, 1, 1, TimeUnit.SECONDS);
    }

    Registration watch(Duration timeout, Runnable onIdle) {
        Watched entry = new Watched(timeout.toNanos(), onIdle);
        watched.put(entry, Boolean.TRUE);
        return entry.registration(watched);
    }

    /** 收到数据，推迟截止时间。 */
    static void touch(Registration registration) {
        if (registration instanceof Watched.Handle handle) {
            handle.owner().deadline = System.nanoTime() + handle.owner().timeoutNanos;
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        watched.clear();
    }

    private void check() {
        long now = System.nanoTime();
        for (Watched entry : watched.keySet()) {
            if (now - entry.deadline > 0 && watched.remove(entry) != null) {
                entry.onIdle.run();
            }
        }
    }

    private static final class Watched {

        final long timeoutNanos;
        final Runnable onIdle;
        volatile long deadline;

        Watched(long timeoutNanos, Runnable onIdle) {
            this.timeoutNanos = timeoutNanos;
            this.onIdle = onIdle;
            this.deadline = System.nanoTime() + timeoutNanos;
        }

        Registration registration(Map<Watched, Boolean> registry) {
            return new Handle(this, registry);
        }

        record Handle(Watched owner, Map<Watched, Boolean> registry) implements Registration {

            @Override
            public void close() {
                registry.remove(owner);
            }
        }
    }
}
```

- `watched` 用 `ConcurrentHashMap` 当作并发安全的集合（值无意义，统一放 `TRUE`）：后台线程遍历的同时，回合线程可能在登记或注销。
- `deadline` 是 `volatile` 的：回合线程写（`touch`），后台线程读。
- 用 `System.nanoTime()` 而不是 `currentTimeMillis()`：后者是"墙上时间"，系统校时会让它跳变；`nanoTime` 只增不减，专门用来量时间间隔。比较时写 `now - deadline > 0` 而不是 `now > deadline`，在数值溢出时也是对的。
- 超时的条目先从表里移除、移除成功才执行动作（`watched.remove(entry) != null`），保证动作只执行一次。
- `touch` 是静态方法，通过 `Registration` 找到对应的条目。这样 `OpenAiChatStream` 只需要持有一个 `Registration`，不需要知道 `IdleWatch` 内部的结构。

#### `OpenAiChatStream`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiChatStream.java
package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.kernel.Registration;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatStream;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.TokenUsage;
import java.io.BufferedReader;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/**
 * 把 SSE 响应体解析成 {@link ChatChunk}。一个 SSE 事件可能产生多个片段，多出来的先缓存，下次 {@link #next()} 再返回。
 *
 * <p>结束标记 {@link ChatChunk.Finished} 在收到 {@code [DONE]} 或流结束时发出：用量通常在最后一个事件里单独到达，
 * 所以不能一看到 finish_reason 就结束。
 *
 * <p>超过 idleTimeout 没有收到任何数据时以 TIMEOUT 失败；取消令牌被取消时关闭连接，使阻塞的读取立即返回。
 */
final class OpenAiChatStream implements ChatStream {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final BufferedReader body;
    private final CancellationToken cancel;
    private final Registration cancelHook;
    private final Registration idleHook;
    private final Deque<ChatChunk> pending = new ArrayDeque<>();
    private String finishReason;
    private TokenUsage usage = TokenUsage.ZERO;
    private boolean finished;
    private volatile boolean timedOut;

    OpenAiChatStream(BufferedReader body, CancellationToken cancel, IdleWatch idleWatch, Duration idleTimeout) {
        this.body = body;
        this.cancel = cancel;
        this.cancelHook = cancel.onCancel(this::closeQuietly);
        this.idleHook = idleWatch.watch(idleTimeout, () -> {
            timedOut = true;
            closeQuietly();
        });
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
        cancelHook.close();
        idleHook.close();
        closeQuietly();
    }

    private String readLine() {
        try {
            String line = body.readLine();
            IdleWatch.touch(idleHook);
            return line;
        } catch (IOException e) {
            cancel.throwIfCancelled();
            if (timedOut) {
                throw new ChatException(ChatException.Kind.TIMEOUT, "模型长时间没有输出，连接已断开");
            }
            throw new ChatException(ChatException.Kind.NETWORK, "读取模型输出时连接中断：" + e.getMessage(), e);
        }
    }

    private void parse(String data) {
        JsonNode event;
        try {
            event = MAPPER.readTree(data);
        } catch (JsonProcessingException e) {
            throw new ChatException(ChatException.Kind.PROTOCOL, "模型返回了无法解析的数据：" + abbreviate(data), e);
        }
        if (event.has("error")) {
            throw new ChatException(ChatException.Kind.SERVER, "模型服务报错：" + event.get("error").path("message").asText(event.get("error").toString()));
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
            throw new ChatException(ChatException.Kind.NETWORK, "模型输出在结束之前中断了");
        }
        pending.add(new ChatChunk.Finished(reason(), usage));
    }

    private FinishReason reason() {
        return "length".equals(finishReason) ? FinishReason.MAX_TOKENS : FinishReason.END_TURN;
    }

    private void closeQuietly() {
        try {
            body.close();
        } catch (IOException e) {
            // 关闭失败不影响结果：连接要么已经断开，要么会被垃圾回收
        }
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

和上一章相比：

- 构造时登记两个回调：取消时关闭连接；空闲超时时标记 `timedOut` 再关闭连接。
- `readLine` 每读到一行就 `touch`，推迟截止时间。
- **读取失败时判断原因**：令牌已取消 → `CancelledException`（`throwIfCancelled` 抛出）；`timedOut` 为真 → 超时；否则是真正的网络中断。三种情况底层都是"连接被关闭导致的 `IOException`"，只有靠这两个标志才能区分。
- `close()` 注销两个回调，再关闭连接。流正常结束后令牌不再持有对它的引用。
- 其余的 `throw` 都加上了分类。

#### `OpenAiChatModel`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiChatModel.java
package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatStream;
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
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/** 以流式方式调用 OpenAI 兼容的 Chat Completions 接口。线程安全。 */
final class OpenAiChatModel implements ChatModel {

    /** 等待响应头的上限。慢模型生成第一个字之前可能要想很久，所以留得比较宽。 */
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);
    /** 流开始后两段数据之间的最长间隔。 */
    private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(120);

    private final HttpClient http;
    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final IdleWatch idleWatch;

    OpenAiChatModel(HttpClient http, URI endpoint, String apiKey, String model, IdleWatch idleWatch) {
        this.http = http;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.model = model;
        this.idleWatch = idleWatch;
    }

    @Override
    public ChatStream stream(ChatRequest request, CancellationToken cancel) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
            .timeout(RESPONSE_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(model, request)));
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        CompletableFuture<HttpResponse<InputStream>> pending =
            http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        var hook = cancel.onCancel(() -> pending.cancel(true));
        HttpResponse<InputStream> response;
        try {
            response = pending.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelledException();
        } catch (ExecutionException e) {
            throw failure(e.getCause());
        } catch (CancellationException e) {
            throw new CancelledException();
        } finally {
            hook.close();
        }
        if (response.statusCode() != 200) {
            throw OpenAiErrors.fromResponse(response.statusCode(), readAll(response.body()));
        }
        BufferedReader body = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        return new OpenAiChatStream(body, cancel, idleWatch, IDLE_TIMEOUT);
    }

    private static ChatException failure(Throwable cause) {
        if (cause instanceof HttpTimeoutException) {
            return new ChatException(ChatException.Kind.TIMEOUT, "等待模型响应超时", cause);
        }
        return new ChatException(ChatException.Kind.NETWORK, "无法连接模型服务：" + cause.getMessage(), cause);
    }

    private static String readAll(InputStream body) {
        try (body) {
            return new String(body.readNBytes(64 * 1024), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
```

**`send` 换成了 `sendAsync`。** 同步的 `send` 阻塞在等待响应头上，没有办法从外部打断（中断线程对它不总是有效）。`sendAsync` 返回一个 `CompletableFuture`，我们登记一个取消回调 `pending.cancel(true)`，然后用 `get()` 等待。取消时 future 被取消，`get()` 立即抛出 `CancellationException`，转成 `CancelledException`。拿到响应头之后立刻注销这个回调（`finally` 里的 `hook.close()`），后面的流由 `OpenAiChatStream` 自己的回调负责。

`ExecutionException` 是异步任务内部抛出的异常的包装，用 `getCause()` 取出真正的原因再分类。

错误响应交给 `OpenAiErrors` 分类。

#### `OpenAiCompatibleProvider`

创建一个 `IdleWatch`，打开模型时传进去：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiCompatibleProvider.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiCompatibleProvider.java
@@ -19,6 +19,7 @@
     private final OpenAiSettings.Provider settings;
     private final Function<String, String> environment;
     private final HttpClient http;
+    private final IdleWatch idleWatch = new IdleWatch();
 
     public OpenAiCompatibleProvider(OpenAiSettings.Provider settings, Function<String, String> environment, HttpClient http) {
         this.settings = settings;
@@ -67,7 +68,7 @@
         if (!settings.models().contains(model)) {
             throw new ConfigurationException(displayName() + " 下没有模型 " + model);
         }
-        return new OpenAiChatModel(http, endpoint(), apiKey().orElse(null), model);
+        return new OpenAiChatModel(http, endpoint(), apiKey().orElse(null), model, idleWatch);
     }
 
     /** API Key：从 apiKeyEnv 指定的环境变量读取。 */
```

现在每个服务商有自己的 `IdleWatch`，而且永远不会关闭（后台线程是守护线程，进程退出时自然结束）。下一章有了插件的生命周期，会改成插件统一创建、停用时关闭。

### 4. `plugins`：Mock

#### `ScriptedStream`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mock/ScriptedStream.java
package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatStream;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/** 按固定间隔逐个吐出预先准备好的片段，模拟网络流式输出。 */
final class ScriptedStream implements ChatStream {

    private final Iterator<ChatChunk> chunks;
    private final CancellationToken cancel;
    private final long delayMillis;

    ScriptedStream(List<ChatChunk> chunks, CancellationToken cancel, long delayMillis) {
        this.chunks = List.copyOf(chunks).iterator();
        this.cancel = cancel;
        this.delayMillis = delayMillis;
    }

    @Override
    public Optional<ChatChunk> next() {
        cancel.throwIfCancelled();
        if (!chunks.hasNext()) {
            return Optional.empty();
        }
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelledException();
        }
        cancel.throwIfCancelled();
        return Optional.of(chunks.next());
    }

    @Override
    public void close() {
    }
}
```

`next()` 在等待前后各检查一次令牌。`sleep` 时被中断（Spring 关闭时会中断回合线程）也当作取消处理。

#### `MockChatModel`

`stream` 多了 `cancel` 参数，传给 `ScriptedStream`：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mock/MockChatModel.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mock/MockChatModel.java
@@ -1,5 +1,6 @@
 package com.pubbge.liharness.plugins.mock;
 
+import com.pubbge.liharness.cancel.CancellationToken;
 import com.pubbge.liharness.llm.ChatChunk;
 import com.pubbge.liharness.llm.ChatModel;
 import com.pubbge.liharness.llm.ChatRequest;
@@ -23,7 +24,7 @@
     private static final long CHUNK_DELAY_MILLIS = 15;
 
     @Override
-    public ChatStream stream(ChatRequest request) {
+    public ChatStream stream(ChatRequest request, CancellationToken cancel) {
         String input = lastUserMessage(request.messages());
         String answer = chat(input);
         long promptTokens = request.messages().stream().mapToLong(m -> Tokens.estimate(m.text())).sum()
@@ -33,7 +34,7 @@
             chunks.add(new ChatChunk.TextDelta(answer.substring(i, Math.min(answer.length(), i + 3))));
         }
         chunks.add(new ChatChunk.Finished(FinishReason.END_TURN, new TokenUsage(promptTokens, Tokens.estimate(answer))));
-        return new ScriptedStream(chunks, CHUNK_DELAY_MILLIS);
+        return new ScriptedStream(chunks, cancel, CHUNK_DELAY_MILLIS);
     }
 
     private static String chat(String input) {
```

### 5. `ChatController`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ChatController.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatResponse;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.llm.TokenUsage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 把前端传来的整段对话发给当前模型，以 SSE 逐段推回回答。后端不保存对话。
 *
 * <p>事件依次为：{@code started}（带回合 id，用于停止）、若干 {@code delta} 与 {@code reasoning}，
 * 最后是 {@code done}、{@code cancelled} 或 {@code error} 之一。
 */
@RestController
class ChatController {

    private final ModelCatalog models;
    private final ExecutorService executor;
    private final Map<String, CancellationToken> running = new ConcurrentHashMap<>();

    ChatController(ModelCatalog models, ExecutorService turnExecutor) {
        this.models = models;
        this.executor = turnExecutor;
    }

    /**
     * 对话为空或最后一条不是用户消息返回 400；没有可用模型返回 422。之后的一切结果都以事件推送。
     */
    @PostMapping("/api/chat")
    SseEmitter chat(@RequestBody Conversation request) {
        List<Message> messages = toMessages(request);
        ResolvedModel model = models.resolve(models.defaultModel());
        String turnId = UUID.randomUUID().toString();
        CancellationToken cancel = new CancellationToken();
        running.put(turnId, cancel);
        SseEmitter emitter = new SseEmitter(0L);
        emitter.onCompletion(cancel::cancel);
        emitter.onError(error -> cancel.cancel());
        executor.execute(() -> {
            try {
                run(model, messages, turnId, cancel, emitter);
            } finally {
                running.remove(turnId);
            }
        });
        return emitter;
    }

    /** 请求停止一个回合。回合不存在或已结束时返回 404。 */
    @DeleteMapping("/api/turns/{turnId}")
    ResponseEntity<Void> cancel(@PathVariable String turnId) {
        CancellationToken cancel = running.get(turnId);
        if (cancel == null) {
            return ResponseEntity.notFound().build();
        }
        cancel.cancel();
        return ResponseEntity.accepted().build();
    }

    /** 在回合线程上调用模型并逐段发给前端。前端断开时发送失败，回合随之取消。 */
    private static void run(ResolvedModel model, List<Message> messages, String turnId, CancellationToken cancel,
            SseEmitter emitter) {
        try {
            send(emitter, "started", Map.of("turnId", turnId, "model", model.id().toString()));
            ChatRequest request = new ChatRequest("", messages, model.info().maxOutputTokens());
            ChatResponse response = model.model().stream(request, cancel).collect(chunk -> {
                if (chunk instanceof ChatChunk.TextDelta delta) {
                    send(emitter, "delta", Map.of("text", delta.text()));
                } else if (chunk instanceof ChatChunk.ReasoningDelta delta) {
                    send(emitter, "reasoning", Map.of("text", delta.text()));
                }
            });
            send(emitter, "done", new Done(model.id().toString(), response.finishReason(), response.usage()));
            emitter.complete();
        } catch (CancelledException e) {
            finish(emitter, "cancelled", Map.of());
        } catch (ChatException e) {
            finish(emitter, "error", new Failure(e.getMessage(), e.kind(), e.kind().retryable()));
        } catch (UncheckedIOException e) {
            cancel.cancel();
            abandon(emitter, e);
        }
    }

    /** 发出最后一个事件并结束响应；前端已经断开时忽略。 */
    private static void finish(SseEmitter emitter, String name, Object data) {
        try {
            send(emitter, name, data);
            emitter.complete();
        } catch (UncheckedIOException e) {
            abandon(emitter, e);
        }
    }

    /** 前端已经断开。连接可能已被容器关闭，这时再结束响应会抛 IllegalStateException，忽略即可。 */
    private static void abandon(SseEmitter emitter, Exception cause) {
        try {
            emitter.completeWithError(cause);
        } catch (IllegalStateException ignored) {
            // 容器已经处理了断开
        }
    }

    private static void send(SseEmitter emitter, String name, Object data) {
        try {
            emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            throw new UncheckedIOException(e instanceof IOException io ? io : new IOException(e));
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

    record Done(String model, FinishReason finishReason, TokenUsage usage) {
    }

    /**
     * @param retryable 稍后重试可能成功，例如限流、网络波动
     */
    record Failure(String message, ChatException.Kind kind, boolean retryable) {
    }
}
```

**正在进行的回合**放在一个 `ConcurrentHashMap<回合 id, 令牌>` 里：`chat` 放入，回合结束时（`finally`）移除，`cancel` 查找。用 `UUID` 作为 id，不可预测，也不会冲突。

**前端断开也会取消。** `emitter.onCompletion` 和 `onError` 在连接结束时被调用，这时取消令牌。前端关窗口、刷新页面，后端不会继续读模型的流、白白消耗 token。正常结束时也会调用 `onCompletion`，这时回合已经结束，取消一个用完的令牌没有任何影响。

**三种结局，三种事件：**

| 异常 | 事件 | 说明 |
|---|---|---|
| 无 | `done` | 正常结束 |
| `CancelledException` | `cancelled` | 用户点了停止 |
| `ChatException` | `error` | 带上消息、分类、能否重试 |

`send` 现在同时捕获 `IllegalStateException`：前端已经断开、emitter 已经结束后再发送，Spring 抛的是这个异常而不是 `IOException`。

**`abandon`：前端断开后的收尾。** 前端断开时，Tomcat 会在它自己的线程里先处理这个错误；等我们的回合线程再调用 `completeWithError`，容器已经不允许应用线程再碰这个请求了，会抛出 `IllegalStateException`。这个异常没人捕获的话，会以"线程里未捕获的异常"打印一大段堆栈。这里把它吞掉：对方已经走了，没什么需要做的。

## 前端改动

`desktop/src/api/types.ts`：新增 `started`、`cancelled` 事件，`error` 带上分类。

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

/** 模型调用失败的分类，对应后端 ChatException.Kind */
export type FailureKind = "AUTHENTICATION" | "RATE_LIMITED" | "NETWORK" | "TIMEOUT" | "SERVER" | "BAD_REQUEST" | "PROTOCOL";

/** POST /api/chat 推送的事件 */
export type ChatEvent =
  | { type: "started"; turnId: string; model: string }
  | { type: "delta"; text: string }
  | { type: "reasoning"; text: string }
  | { type: "done"; model: string; finishReason: FinishReason; usage: TokenUsage }
  | { type: "cancelled" }
  | { type: "error"; message: string; kind: FailureKind; retryable: boolean };
```

`desktop/src/api/client.ts`：末尾加了 `cancelTurn`。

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

/** 请求停止一个回合 */
export const cancelTurn = (turnId: string) => call<void>(`/api/turns/${turnId}`, { method: "DELETE" });
```

`desktop/src/Chat.tsx`：记下回合 id，停止按钮调用 `cancelTurn`；处理 `cancelled` 事件。被停止的回答如果已经有内容，下次发送时保留已经输出的部分作为历史。

```tsx
// desktop/src/Chat.tsx
import { useEffect, useRef, useState } from "react";
import { cancelTurn, chat } from "./api/client";
import type { ChatEvent, ChatLine, TokenUsage } from "./api/types";
import { Composer } from "./components/Composer";
import { Logo } from "./components/Icon";
import { Markdown } from "./components/Markdown";

/** 界面上的一条消息。streaming：模型还在输出；notice：回答被截断、已停止等提示；error：这次调用失败的原因 */
type Item = {
  role: "user" | "assistant";
  turnId?: string;
  text: string;
  reasoning?: string;
  streaming?: boolean;
  notice?: string;
  error?: string;
  model?: string;
  usage?: TokenUsage;
};

/** 主区域：对话和输入框。对话只保存在前端，每次把完整的历史发给后端 */
export function Chat() {
  const [items, setItems] = useState<Item[]>([]);
  const bottomRef = useRef<HTMLDivElement>(null);
  const busy = items.some((i) => i.streaming);
  const runningTurn = items.find((i) => i.streaming)?.turnId;

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: "end" });
  }, [items]);

  /** 修改最后一条（正在输出的助手消息） */
  function updateLast(change: (item: Item) => Item) {
    setItems((prev) => [...prev.slice(0, -1), change(prev[prev.length - 1])]);
  }

  function apply(e: ChatEvent) {
    switch (e.type) {
      case "started":
        return updateLast((i) => ({ ...i, turnId: e.turnId, model: e.model }));
      case "delta":
        return updateLast((i) => ({ ...i, text: i.text + e.text }));
      case "reasoning":
        return updateLast((i) => ({ ...i, reasoning: (i.reasoning ?? "") + e.text }));
      case "done":
        return updateLast((i) => ({
          ...i,
          streaming: false,
          model: e.model,
          usage: e.usage,
          notice: e.finishReason === "MAX_TOKENS" ? "回答达到输出长度上限被截断了" : undefined,
        }));
      case "cancelled":
        return updateLast((i) => ({ ...i, streaming: false, notice: "已停止" }));
      case "error":
        return updateLast((i) => ({ ...i, streaming: false, error: e.retryable ? `${e.message}（可以稍后重试）` : e.message }));
    }
  }

  async function send(text: string) {
    // 失败的回答不发给模型；停止的回答只保留已经输出的部分
    const history: ChatLine[] = items.filter((i) => !i.error && (i.role === "user" || i.text)).map((i) => ({ role: i.role, text: i.text }));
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
        <Composer busy={busy} onSend={(t) => void send(t)} onStop={runningTurn ? () => void cancelTurn(runningTurn) : undefined} />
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
              {item.model} · 输入 {item.usage.input} / 输出 {item.usage.output} tokens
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

### 停止

用 Mock 模型就能测（不设 Key）。在终端里开一个请求：

```bash
curl -N http://127.0.0.1:8765/api/chat \
  -H "Authorization: Bearer dev-token" \
  -H "Accept: text/event-stream, application/json" \
  -H "Content-Type: application/json" \
  -d '{"messages":[{"role":"user","text":"随便说一段比较长的话，这样能来得及停止它"}]}'
```

第一个事件里有 `turnId`。趁它还在输出，另开一个终端：

```bash
curl -i -X DELETE http://127.0.0.1:8765/api/turns/<上面的 turnId> -H "Authorization: Bearer dev-token"
# HTTP/1.1 202
```

第一个终端的输出停住，最后是 `event:cancelled`。再执行一次 DELETE，返回 404（回合已经结束）。

桌面应用里：问一个长问题，回答过程中点停止按钮，输出立即停止，显示"已停止"。

### 错误分类

| 怎么制造 | 预期的 error 事件 |
|---|---|
| `DEEPSEEK_API_KEY=sk-错的` | `kind: AUTHENTICATION`，`API Key 无效或没有权限（HTTP 401）：Authentication Fails…` |
| 启动时加 `--liharness.openai.base-url=http://127.0.0.1:9` | `kind: NETWORK`，`retryable: true` |
| 断网后提问 | `kind: NETWORK` |

## 常见问题

**关掉窗口或刷新页面后，后端日志里出现 `A non-container (application) thread attempted to use the AsyncContext after an error`。** 说明漏掉了 `abandon` 里对 `IllegalStateException` 的处理。

**停止之后 DeepSeek 的用量还在增加。** 检查 `OpenAiChatStream` 是否登记了取消回调去关闭连接。只抛异常不关连接的话，服务端还在继续生成。

## 小结

现在有了一套完整的取消机制：一个令牌贯穿整个调用，检查点 + 回调两种配合方式；错误按照"用户该怎么办"分类。

接下来要处理组装的问题：服务商是在 `ModelConfiguration` 里写死的，`IdleWatch` 没人负责关闭，以后要加的工具、存储等各种能力也都需要一个统一的方式挂到系统上。→ [第 05 章](05-plugin-kernel.md)：插件内核。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[03 拆分模块：模型接口与 Mock 模型](03-model-interface.md) · 下一章：[05 插件内核](05-plugin-kernel.md)
<!-- nav:end -->
