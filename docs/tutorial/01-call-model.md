# 01 直接调用模型

## 本章目标

让后端真正去问模型：前端把对话发给后端，后端调用 DeepSeek 的 Chat Completions 接口，等模型说完，把整段回答返回给前端。

做完之后：在输入框里问一句话，等几秒，助手的完整回答一次性出现，下面显示这次用了多少 token。连续问几句，模型能记得前面说过什么。

这一章刻意用最直接的写法：没有接口抽象、没有流式输出、配置写在 `application.yaml` 里、对话保存在前端。先让它跑起来，后面每一章解决这里留下的一个问题。

## 背景知识：Chat Completions 接口

几乎所有国内外模型服务（DeepSeek、通义千问、Kimi、智谱 GLM、本地的 Ollama……）都兼容 OpenAI 定义的 Chat Completions 接口。只要实现这一个协议，换服务商只需要换地址、Key 和模型名。

先用 curl 直接调一次，感受一下协议长什么样：

```bash
curl https://api.deepseek.com/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer $DEEPSEEK_API_KEY" \
  -d '{
    "model": "deepseek-chat",
    "messages": [
      {"role": "user", "content": "我叫小明"},
      {"role": "assistant", "content": "你好，小明！"},
      {"role": "user", "content": "我叫什么？"}
    ]
  }'
```

响应（省略了一些字段）：

```json
{
  "id": "…",
  "model": "deepseek-chat",
  "choices": [
    {
      "index": 0,
      "message": { "role": "assistant", "content": "你叫小明。" },
      "finish_reason": "stop"
    }
  ],
  "usage": { "prompt_tokens": 21, "completion_tokens": 4, "total_tokens": 25 }
}
```

这个协议有三点要记住，它们会影响后面所有的设计：

1. **模型是无状态的。** 服务端不记得你上一次问了什么。想让它"记得"，每次都要把完整的历史放进 `messages` 发过去。上面第三条能答出"小明"，完全是因为前两条也一起发了。所以"对话记录保存在哪里、怎么拼成 `messages`"是 Harness 要解决的核心问题之一（[第 06 章](06-settings.md)会专门处理）。
2. **`messages` 里每条消息有一个角色。** 本章只用到 `user`（用户说的）和 `assistant`（模型说的）。[第 07 章](07-sessions.md)加工具时会用到第三种 `tool`。系统提示词虽然在协议里也写作一条 `role: system` 的消息，但在我们的设计里它不算对话消息，[第 07 章](07-sessions.md)单独处理。
3. **`usage` 告诉你这次花了多少 token。** `prompt_tokens` 是输入（你发过去的全部内容），`completion_tokens` 是输出。因为每次都要发完整历史，对话越长，输入 token 越多，这是[第 14 章](14-compaction.md)要做上下文压缩的原因。

## 设计

```mermaid
flowchart LR
    UI["前端 Chat.tsx<br/>保存完整对话"] -- "POST /api/chat<br/>{messages: [...]}" --> C["ChatController<br/>HTTP 边界：校验、转换"]
    C -- "List&lt;Message&gt;" --> M["OpenAiChatModel<br/>协议适配：拼请求、发请求、解析响应"]
    M -- "HTTP" --> API["DeepSeek<br/>/chat/completions"]
    M -- "ChatResponse" --> C
    C -- "{text, usage}" --> UI
```

本章新增的类分成三组：

| 包 | 类 | 负责 |
|---|---|---|
| `server.llm` | `Role`、`Message`、`TokenUsage`、`ChatResponse`、`ChatException` | 描述"对话"本身的数据类型，**和具体服务商无关** |
| `server.openai` | `OpenAiProperties`、`OpenAiRequests`、`OpenAiChatModel` | 把上面的数据类型翻译成 OpenAI 协议的 JSON，发请求，再翻译回来 |
| `server.web` | `ChatController` | HTTP 接口：校验请求、把前端的 JSON 转成 `Message` |

为什么要单独分出 `llm` 包，而不是让 Controller 直接拼 OpenAI 的 JSON？因为将来要接的不只是 OpenAI 协议（[第 04 章](04-cancel-and-errors.md)会加一个 Mock 模型，以后还可能有 Anthropic、Gemini）。系统的其他部分只应该和"消息、回复、用量"这些概念打交道，不应该知道 `choices[0].message.content` 这种协议细节。协议细节全部关在 `openai` 包里。

**为什么对话保存在前端？** 这是最简单的做法：后端完全无状态，每次请求都自带完整历史，和模型协议本身的形状一致。代价是刷新页面对话就没了，而且以后加了工具调用，前端要保存的东西会越来越复杂。[第 06 章](06-settings.md)会把对话挪到后端。

### 为什么用 JDK 自带的 `HttpClient`

调用 HTTP 接口有很多选择：

| 方案 | 不选的原因 |
|---|---|
| OpenAI 官方 Java SDK | 只认 OpenAI 自己的字段，各家兼容服务的扩展字段（比如 DeepSeek 的 `reasoning_content`）拿不到；而且把协议藏起来了，不利于理解 |
| Spring AI | 功能很全，但抽象层次很高，它自己就是一个 Harness 的一部分。我们要学的正是这一层怎么实现。以后可以把它当作一个模型服务商接进来 |
| `RestTemplate` / `WebClient` | 依赖 Spring。[第 04 章](04-cancel-and-errors.md)以后模型调用的代码会移到不依赖 Spring 的模块里，所以从一开始就不用 |
| **`java.net.http.HttpClient`** | JDK 11 起自带，零依赖，支持同步和异步，下一章流式输出也直接用得上 |

## 跟着写

### 1. `llm` 包：和服务商无关的数据类型

#### `Role`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/Role.java
package com.pubbge.liharness.server.llm;

/** 消息的发送方。 */
public enum Role {
    USER,
    ASSISTANT
}
```

只有两种角色。用枚举而不是字符串 `"user"`、`"assistant"`：拼错了编译器会告诉你，`switch` 漏了分支编译器也会告诉你（下面 `OpenAiRequests` 里马上就会用到这个好处）。

#### `Message`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/Message.java
package com.pubbge.liharness.server.llm;

import java.util.Objects;

/** 对话中的一条消息。 */
public record Message(Role role, String text) {

    public Message {
        Objects.requireNonNull(role, "role");
        text = text == null ? "" : text;
    }

    public static Message user(String text) {
        return new Message(Role.USER, text);
    }

    public static Message assistant(String text) {
        return new Message(Role.ASSISTANT, text);
    }
}
```

几个 Java 17 的写法：

- **record**：一行声明出不可变的数据类，自动生成构造器、访问方法 `role()` / `text()`、`equals`、`hashCode`、`toString`。消息一旦产生就不该被改，正适合用 record。
- **紧凑构造器** `public Message { ... }`：没有参数列表，在字段赋值之前执行。这里用它做两件事：`role` 不允许为空（早失败，出错的地方离原因最近）；`text` 为空时换成空字符串，后面的代码就不用到处判 null。
- **静态工厂** `Message.user(...)`、`Message.assistant(...)`：比 `new Message(Role.USER, ...)` 读起来更清楚。[第 07 章](07-sessions.md)消息会多出工具调用相关的字段，到时候构造器参数变多，工厂方法的好处会更明显。

#### `TokenUsage`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/TokenUsage.java
package com.pubbge.liharness.server.llm;

/** 一次或多次模型调用消耗的 token 数。 */
public record TokenUsage(long input, long output) {

    public static final TokenUsage ZERO = new TokenUsage(0, 0);

    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(input + other.input, output + other.output);
    }
}
```

`input` / `output` 对应协议里的 `prompt_tokens` / `completion_tokens`。我们用自己的名字，不照搬协议的命名，因为不同服务商的叫法不一样（Anthropic 叫 `input_tokens` / `output_tokens`）。

`plus` 现在还用不上，[第 07 章](07-sessions.md)一次回答会调用好几次模型，需要把每次的用量加起来。`ZERO` 是一个常量，避免到处 `new TokenUsage(0, 0)`。

#### `ChatResponse`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/ChatResponse.java
package com.pubbge.liharness.server.llm;

/** 一次模型调用的回复。 */
public record ChatResponse(String text, TokenUsage usage) {

    public ChatResponse {
        text = text == null ? "" : text;
        usage = usage == null ? TokenUsage.ZERO : usage;
    }
}
```

一次调用的结果：回答的文字和用量。同样在紧凑构造器里把 null 换成默认值。

#### `ChatException`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/ChatException.java
package com.pubbge.liharness.server.llm;

/** 模型调用失败。消息面向用户，说明失败的原因。 */
public final class ChatException extends RuntimeException {

    public ChatException(String message) {
        super(message);
    }

    public ChatException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

调用模型可能因为各种原因失败：没配置 Key、网络不通、Key 错了、服务端出错……全部包装成这一个异常，消息直接写给用户看。

为什么继承 `RuntimeException` 而不是 `Exception`？如果是受检异常，调用链上每一层都要声明 `throws` 或者 catch，而中间层其实什么也做不了，只能往上抛。最终由 `ApiExceptionHandler` 统一转成 HTTP 响应。

[第 03 章](03-model-interface.md)会给它加上错误分类（认证失败、限流、超时……），决定哪些错误值得自动重试。

### 2. `openai` 包：协议适配

#### `OpenAiProperties`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/openai/OpenAiProperties.java
package com.pubbge.liharness.server.openai;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 要调用的 OpenAI 兼容服务，前缀 {@code liharness.openai}。
 *
 * @param baseUrl 接口根地址，版本前缀（如 /v1）写在这里
 * @param apiKey  为空时无法调用
 * @param model   发给服务端的模型名
 */
@ConfigurationProperties("liharness.openai")
public record OpenAiProperties(String baseUrl, String apiKey, String model) {
}
```

和 `ServerProperties` 一样的写法，绑定 `liharness.openai.*`。Spring 会自动把 yaml 里的 `base-url` 对应到 `baseUrl`（这叫宽松绑定）。

不需要额外注册：启动类上的 `@ConfigurationPropertiesScan` 会扫描到所有带 `@ConfigurationProperties` 的类。

在 `application.yaml` 的 `liharness:` 下面加上：

```yaml
  openai:
    base-url: https://api.deepseek.com
    model: deepseek-chat
    api-key: ${DEEPSEEK_API_KEY:}
```

加完之后 `liharness` 这一节是这样的：

```yaml
liharness:
  data-dir: ${user.home}/.liharness
  token: ${LIHARNESS_TOKEN:}
  parent-pid: ${LIHARNESS_PARENT_PID:}
  openai:
    base-url: https://api.deepseek.com
    model: deepseek-chat
    api-key: ${DEEPSEEK_API_KEY:}
```

`${DEEPSEEK_API_KEY:}` 的意思是"读环境变量 `DEEPSEEK_API_KEY`，没有就是空字符串"。**Key 绝不能直接写进 yaml**：这个文件会被提交到 git。现在先用环境变量凑合，[第 05 章](05-plugin-kernel.md)会改成单独的、只有当前用户可读的凭据文件，并且可以在界面上填写。

这里也能看出为什么 `ServerProperties` 不需要改：它只声明了 `dataDir`、`token`、`parentPid` 三个字段，Spring 绑定时会忽略它不认识的 `openai` 子节点，那一节交给 `OpenAiProperties`。

#### `OpenAiRequests`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/openai/OpenAiRequests.java
package com.pubbge.liharness.server.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pubbge.liharness.server.llm.Message;
import java.util.List;

/** 生成 Chat Completions 的请求体。 */
final class OpenAiRequests {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpenAiRequests() {
    }

    static String body(String model, List<Message> messages) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", model);
        ArrayNode array = body.putArray("messages");
        for (Message message : messages) {
            String role = switch (message.role()) {
                case USER -> "user";
                case ASSISTANT -> "assistant";
            };
            array.addObject().put("role", role).put("content", message.text());
        }
        return body.toString();
    }
}
```

把 `model` 和消息列表变成请求体 JSON。

**为什么用 Jackson 的树模型（`ObjectNode`）而不是定义一堆请求类再序列化？** Chat Completions 的请求有几十个可选字段，各家兼容服务还有自己的扩展字段，而我们只用其中几个。用树模型想加什么字段就 `put` 什么，不用为每个字段写一个类。下一章加 `stream`，[第 07 章](07-sessions.md)加 `tools`，都只是多几行 `put`。

**`switch` 表达式不写 `default`。** 对枚举做 `switch` 表达式时，如果覆盖了全部常量，可以不写 `default`；以后 `Role` 加了新值（[第 07 章](07-sessions.md)会加 `TOOL`），这里会直接编译失败，提醒你处理新角色。如果写了 `default`，新角色就会悄无声息地走默认分支。

类是 `final`、构造器是 `private`：这是一个纯工具类，不该被继承或实例化。`ObjectMapper` 是线程安全的，做成静态常量全局共用。

#### `OpenAiChatModel`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/openai/OpenAiChatModel.java
package com.pubbge.liharness.server.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.server.llm.ChatException;
import com.pubbge.liharness.server.llm.ChatResponse;
import com.pubbge.liharness.server.llm.Message;
import com.pubbge.liharness.server.llm.TokenUsage;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import org.springframework.stereotype.Component;

/** 调用 OpenAI 兼容的 Chat Completions 接口，等模型说完后一次性返回。线程安全。 */
@Component
public class OpenAiChatModel {

    /** 等待完整回答的上限。长回答可能要生成一两分钟。 */
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);

    private static final ObjectMapper MAPPER = new ObjectMapper();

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
     * @throws ChatException 没有配置 API Key、连接失败、服务端返回错误或响应无法解析
     */
    public ChatResponse call(List<Message> messages) {
        String apiKey = properties.apiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw new ChatException("没有配置 API Key：设置环境变量 DEEPSEEK_API_KEY 后重新启动");
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(properties.baseUrl() + "/chat/completions"))
            .timeout(RESPONSE_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + apiKey)
            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(properties.model(), messages)))
            .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw new ChatException("等待模型响应超时", e);
        } catch (IOException e) {
            throw new ChatException("无法连接模型服务：" + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChatException("调用被中断", e);
        }
        if (response.statusCode() != 200) {
            throw new ChatException("模型服务返回 HTTP " + response.statusCode() + "：" + abbreviate(response.body()));
        }
        return parse(response.body());
    }

    private static ChatResponse parse(String body) {
        JsonNode root;
        try {
            root = MAPPER.readTree(body);
        } catch (JsonProcessingException e) {
            throw new ChatException("模型服务的响应不是合法的 JSON：" + abbreviate(body), e);
        }
        JsonNode message = root.path("choices").path(0).path("message");
        if (message.isMissingNode()) {
            throw new ChatException("模型服务的响应里没有 choices[0].message：" + abbreviate(body));
        }
        JsonNode usage = root.path("usage");
        return new ChatResponse(message.path("content").asText(""),
            new TokenUsage(usage.path("prompt_tokens").asLong(), usage.path("completion_tokens").asLong()));
    }

    private static String abbreviate(String text) {
        String trimmed = text == null ? "" : text.strip();
        return trimmed.length() > 200 ? trimmed.substring(0, 200) + "…" : trimmed;
    }
}
```

这是本章的核心。逐段看：

**`@Component` 和构造器注入。** Spring 创建它时把 `OpenAiProperties` 传进构造器。字段都是 `final`，创建之后不会变，所以多个请求同时调用 `call` 也是安全的——注释里写的"线程安全"就是这个意思。

**`HttpClient` 只创建一个，所有调用共用。** `HttpClient` 内部维护连接池，复用 TCP 连接和 TLS 会话。每次调用都 `new` 一个，每次都要重新握手，既慢又浪费。

**两个超时，管的是不同阶段：**

| 超时 | 设在哪 | 管什么 | 取值 |
|---|---|---|---|
| `connectTimeout` | `HttpClient` | 建立 TCP 连接 | 15 秒。连接都建立不了，说明网络或地址有问题，没必要久等 |
| `timeout` | `HttpRequest` | 从发出请求到收到响应 | 120 秒。非流式调用要等模型把整段回答都生成完，长回答可能要一两分钟 |

**`HTTP_1_1`。** `HttpClient` 默认先尝试 HTTP/2。有些兼容服务、反向代理和本地模型服务对 HTTP/2 支持不好，出现过连接被重置的问题；下一章的 SSE 流式响应在 HTTP/1.1 上也最稳妥。性能上对我们没有区别：一次对话就是一个请求。

**先检查 Key。** 没配置就直接抛异常，给出"怎么改"的提示，而不是把空 Key 发出去，等服务端回一个难懂的 401。

**异常处理分三种：**

- `HttpTimeoutException`：超时。它是 `IOException` 的子类，所以要放在前面先捕获。
- `IOException`：连接不上、连接中途断开。错误消息直接用异常的 `getMessage()`。
- `InterruptedException`：调用线程被中断。规矩是**恢复中断标志**（`Thread.currentThread().interrupt()`）再抛出，让上层还能知道"有人要求这个线程停下来"。直接吞掉中断是 Java 并发里很常见的错误。

**非 200 的响应。** 把状态码和响应体的开头放进错误消息。服务端的错误说明通常就在响应体里（比如 `"Authentication Fails"`），比单独一个状态码有用得多。`abbreviate` 截到 200 个字符，防止一个几 KB 的 HTML 错误页撑满界面。

**解析响应用 `path()` 而不是 `get()`。** `get()` 遇到不存在的字段返回 null，链式调用 `get("choices").get(0)` 中间任何一环缺失都会 NPE。`path()` 返回一个"缺失节点"，可以一路点下去，最后用 `isMissingNode()` 判断或者用 `asText("")` 给默认值。模型服务的响应格式我们控制不了，解析时要宽容。

只取 `choices[0]`：请求里没有指定 `n`（一次生成几个候选回答），默认就只有一个。

### 3. `web` 包：HTTP 接口

#### `ChatController`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ChatController.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.server.llm.ChatResponse;
import com.pubbge.liharness.server.llm.Message;
import com.pubbge.liharness.server.llm.TokenUsage;
import com.pubbge.liharness.server.openai.OpenAiChatModel;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 把前端传来的整段对话发给模型，返回模型的回答。后端不保存对话。 */
@RestController
class ChatController {

    private final OpenAiChatModel model;

    ChatController(OpenAiChatModel model) {
        this.model = model;
    }

    /**
     * @return 模型的回答；对话为空或最后一条不是用户消息返回 400，模型调用失败返回 502
     */
    @PostMapping("/api/chat")
    Reply chat(@RequestBody Conversation request) {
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
        ChatResponse response = model.call(messages);
        return new Reply(response.text(), response.usage());
    }

    /** 一条消息，role 为 user 或 assistant。 */
    record Line(String role, String text) {
    }

    record Conversation(List<Line> messages) {
    }

    record Reply(String text, TokenUsage usage) {
    }
}
```

**请求和响应用嵌套的 record 定义。** `Line`、`Conversation`、`Reply` 只属于这个接口，放在 Controller 里面，不会污染其他地方。Spring 用 Jackson 把请求体 `{"messages":[{"role":"user","text":"…"}]}` 绑定到 record，靠的就是父工程里开启的参数名保留。

**为什么不直接用 `Message` 接收请求？** `Message` 是内部的数据类型，`role` 是枚举 `USER`；前端发的是小写的 `"user"`。如果让 HTTP 格式直接决定内部类型的样子，以后改任何一边都会牵连另一边。在边界上做一次显式转换，内外各自可以独立演变。转换时顺便校验：未知的角色返回 400。

**校验最后一条必须是用户消息。** 发给模型的对话如果以助手消息结尾，模型的行为是不确定的（有的会接着往下写，有的会报错）。在入口拦住，错误信息也更清楚。

**为什么模型调用失败返回 502？** 502 Bad Gateway 的语义是"我作为网关，上游服务出错了"，正好描述"后端没问题，是模型服务出了问题"。前端不用区分状态码，直接显示 `message`。

#### `ApiExceptionHandler`

加一个 `ChatException` 的映射：

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ApiExceptionHandler.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.server.llm.ChatException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 把异常映射成 HTTP 状态码，响应体为 {@code {"message": "..."}}，前端原样展示。 */
@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler(BadRequestException.class)
    ResponseEntity<Map<String, String>> badRequest(BadRequestException e) {
        return body(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** 模型调用失败。 */
    @ExceptionHandler(ChatException.class)
    ResponseEntity<Map<String, String>> model(ChatException e) {
        return body(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    private static ResponseEntity<Map<String, String>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message == null ? status.getReasonPhrase() : message));
    }
}
```

## 前端改动

把下面三个文件整个替换掉。

`desktop/src/api/types.ts`：加了对话相关的类型。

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

/** POST /api/chat 的响应 */
export type ChatReply = { text: string; usage: TokenUsage };
```

`desktop/src/api/client.ts`：末尾加了 `chat()`。

```ts
// desktop/src/api/client.ts
import { invoke } from "@tauri-apps/api/core";
// 注意：fetch 从 Tauri HTTP 插件导入，不是浏览器自带的那个。
// 请求由 Rust 进程发出，不涉及浏览器跨域，后端不需要开放 CORS；
// 能访问哪些地址由 capabilities/default.json 里的白名单决定（只允许 127.0.0.1）。
import { fetch } from "@tauri-apps/plugin-http";
import type { BackendInfo, BackendStatus, ChatLine, ChatReply } from "./types";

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

/** 把整段对话发给后端，等模型说完后拿到完整回答 */
export const chat = (messages: ChatLine[]) => call<ChatReply>("/api/chat", json("POST", { messages }));
```

`desktop/src/Chat.tsx`：对话保存在组件状态里；发送时先显示用户消息和一个"思考中"的占位，拿到回答后替换占位。调用失败的回答会显示成红色，并且不会被放进下一次请求的历史里。

```tsx
// desktop/src/Chat.tsx
import { useEffect, useRef, useState } from "react";
import { chat } from "./api/client";
import type { ChatLine, TokenUsage } from "./api/types";
import { Composer } from "./components/Composer";
import { Logo } from "./components/Icon";
import { Markdown } from "./components/Markdown";

/** 界面上的一条消息。pending：正在等模型回答；error：这次调用失败的原因 */
type Item = { role: "user" | "assistant"; text: string; pending?: boolean; error?: string; usage?: TokenUsage };

/** 主区域：对话和输入框。对话只保存在前端，每次把完整的历史发给后端 */
export function Chat() {
  const [items, setItems] = useState<Item[]>([]);
  const bottomRef = useRef<HTMLDivElement>(null);
  const busy = items.some((i) => i.pending);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: "end" });
  }, [items]);

  async function send(text: string) {
    // 失败的回答不发给模型
    const history: ChatLine[] = items.filter((i) => !i.error).map((i) => ({ role: i.role, text: i.text }));
    history.push({ role: "user", text });
    setItems((prev) => [...prev, { role: "user", text }, { role: "assistant", text: "", pending: true }]);
    let reply: Item;
    try {
      const r = await chat(history);
      reply = { role: "assistant", text: r.text, usage: r.usage };
    } catch (e) {
      reply = { role: "assistant", text: "", error: e instanceof Error ? e.message : String(e) };
    }
    setItems((prev) => [...prev.slice(0, -1), reply]);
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
  return (
    <div className={`msg-assistant${item.error ? " error" : ""}`}>
      <div className="avatar">
        <Logo size={26} />
      </div>
      <div className="msg-body">
        {item.pending && (
          <div className="thinking">
            <span />
            <span />
            <span />
          </div>
        )}
        {item.text && <Markdown text={item.text} />}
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
```

## 验证

### 用 curl 验证后端

```bash
./mvnw -q package -DskipTests
export DEEPSEEK_API_KEY=sk-你的Key
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev
```

另开一个终端：

```bash
curl -s http://127.0.0.1:8765/api/chat \
  -H "Authorization: Bearer dev-token" \
  -H "Content-Type: application/json" \
  -d '{"messages":[
        {"role":"user","text":"我叫小明"},
        {"role":"assistant","text":"你好，小明！"},
        {"role":"user","text":"我叫什么？"}]}'
# {"text":"你叫小明。","usage":{"input":21,"output":4}}
```

再试几种出错的情况，看错误信息是不是说清楚了原因：

| 怎么制造 | 预期响应 |
|---|---|
| 不设 `DEEPSEEK_API_KEY` 启动 | 502，`没有配置 API Key：设置环境变量 DEEPSEEK_API_KEY 后重新启动` |
| `DEEPSEEK_API_KEY=sk-错的` | 502，`模型服务返回 HTTP 401：{"error":{"message":"Authentication Fails…` |
| 启动时加 `--liharness.openai.base-url=http://127.0.0.1:9` | 502，`无法连接模型服务：…`（具体内容取决于异常，有的异常消息为空，会显示 `null`） |
| 请求体 `{"messages":[]}` | 400，`对话的最后一条必须是用户消息` |

### 在桌面应用里验证

桌面应用启动的 Java 进程会继承 `npm run tauri dev` 所在终端的环境变量，所以要在同一个终端里先设置 Key：

```bash
export DEEPSEEK_API_KEY=sk-你的Key
cd desktop
npm run tauri dev
```

1. 问"我叫小明"，等几秒，整段回答出现，下面显示 token 用量。
2. 再问"我叫什么？"，模型能答出"小明"。
3. 留意第二次的输入 token 比第一次多：历史越长，每次发送的内容越多。

## 常见问题

**桌面应用里提示"没有配置 API Key"，但我明明设置了。** 环境变量要在启动 `npm run tauri dev` 之前、在同一个终端里设置。如果是从访达双击打开的应用，它读不到终端里的环境变量。

**连接超时。** DeepSeek 在国内可以直连。如果你用的服务需要代理，`HttpClient` 不会读取 `HTTPS_PROXY` 环境变量，要用 JVM 参数指定：`java -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7890 -jar ...`。

**请求体字段全是 null，报"对话的最后一条必须是用户消息"。** 检查父工程的 `maven-compiler-plugin` 是否开启了 `<parameters>true</parameters>`。没有参数名，Jackson 无法把 JSON 字段对应到 record 的构造器参数。

## 小结

现在有了一个能用的对话：前端保存历史，每次整段发给后端；后端翻译成 OpenAI 协议调用模型，再把结果翻译回来。

用起来会马上发现几个问题，它们就是接下来几章要解决的：

- **要等模型全部说完才能看到回答**，长回答要干等十几秒。→ [第 02 章](02-streaming.md)：流式输出
- **没有 Key 就什么都做不了**，调试界面也得花钱；`ChatController` 直接依赖具体的 `OpenAiChatModel`。→ [第 03 章](03-model-interface.md)：模型接口与 Mock 模型
- **没法中途停止**；出错时只有一句笼统的说明，也不知道该不该重试。→ [第 04 章](04-cancel-and-errors.md)：取消与错误处理
- **Key 只能放在环境变量里**，换模型要改 yaml、重新打包。→ 第 [05](05-plugin-kernel.md)、[06](06-settings.md) 章：插件内核与配置
- **刷新页面对话就没了。** → [第 07 章](07-sessions.md)：会话事件日志

<!-- nav:start -->
---

[目录](README.md) · 上一章：[00 起点：工程骨架](00-starting-point.md) · 下一章：[02 流式输出](02-streaming.md)
<!-- nav:end -->
