# 03 拆分模块：模型接口与 Mock 模型

## 本章目标

到目前为止，所有代码都在 `liharness-server` 里，`ChatController` 直接依赖 `OpenAiChatModel`。这一章做一次重构：

1. 把"模型"抽象成接口：`ChatModel`（能对话的模型）、`ModelProvider`（模型服务商）、`ModelCatalog`（所有服务商的汇总）。
2. 拆出两个新模块：`liharness-api`（接口和数据类型，纯 Java）和 `liharness-plugins`（具体实现：OpenAI 兼容服务、Mock）。
3. 加一个不联网的 **Mock 模型**，没有 API Key 也能完整地跑通整个流程。

做完之后：不设置 `DEEPSEEK_API_KEY` 启动，问一句话，回答是"（Mock 模型）已收到：……"，逐字出现，下面显示 `mock/echo`。设置了 Key 就自动用 DeepSeek。

## 为什么现在重构

上一章结束时的依赖关系是这样的：

```mermaid
flowchart LR
    C[ChatController] --> M[OpenAiChatModel] --> P[OpenAiProperties]
    M --> L["llm 包的数据类型"]
    C --> L
```

问题在于 Controller 认识的是一个**具体的类**。想加一个 Mock 模型、或者再接一家协议不同的服务，就得改 Controller。而后面的章节里，会有越来越多的地方需要调用模型（Agent 循环、上下文压缩、设置页的"测试连接"），它们都不应该关心背后是哪家服务。

解决办法是经典的"依赖接口而不是实现"：调用方只依赖 `ChatModel` 接口，具体是哪个实现由组装代码决定。

### 为什么要拆模块，而不只是拆包

在同一个模块里，"只依赖接口"是一个约定，没有任何东西阻止你在 Controller 里 `new OpenAiChatModel(...)`。拆成模块之后，依赖关系由 Maven 强制：

```mermaid
flowchart TB
    server["liharness-server<br/>Spring Boot：组装、HTTP"] --> plugins["liharness-plugins<br/>OpenAI 兼容、Mock"]
    plugins --> api["liharness-api<br/>接口与数据类型"]
    server --> api
```

- `liharness-api` **只依赖 JDK**。它定义"什么是模型、什么是消息"，是所有其他模块的共同语言。
- `liharness-plugins` 只依赖 `api`（和 Jackson）。它**看不到** Spring，也看不到 server。
- `liharness-server` 是唯一认识 Spring 的模块，负责把具体实现组装起来。

为什么 api 和 plugins 要坚持不依赖 Spring？两个原因：

1. **将来要支持外部插件**（别人写的 jar）。插件作者只需要依赖一个很小的 `liharness-api`，不应该被迫引入整个 Spring。
2. **可测试、可复用**。不依赖 Spring 的代码可以直接 `new` 出来测试，也可以将来放进别的程序里用。

父工程里早就为这件事准备好了 `maven-enforcer-plugin`：哪个模块声明了它，哪个模块一旦依赖 Spring，构建就失败。api 和 plugins 都声明了。

## 设计

### 三个接口

```mermaid
classDiagram
    class ModelCatalog {
        +providers() List~ModelProvider~
        +defaultModel() ModelId
        +resolve(ModelId) ResolvedModel
    }
    class ModelProvider {
        +name() String
        +displayName() String
        +models() List~ModelInfo~
        +unavailableReason() Optional~String~
        +open(model) ChatModel
    }
    class ChatModel {
        +stream(ChatRequest) ChatStream
    }
    ModelCatalog --> ModelProvider : 汇总
    ModelProvider --> ChatModel : open
```

为什么是三层，而不是只有一个 `ChatModel`？

- **`ChatModel` 是"一个具体的模型"**，比如 DeepSeek 的 `deepseek-chat`。它只有一个方法：发请求、拿回流。它已经绑定好了地址、Key、模型名，调用方不需要再传这些。
- **`ModelProvider` 是"一家服务商"**，比如 DeepSeek。一家服务商下面有多个模型（`deepseek-chat`、`deepseek-reasoner`），共用同一个地址和 Key。它负责回答"有哪些模型""现在能不能用（比如缺 Key）"，以及"打开某个模型"。
- **`ModelCatalog` 是"所有服务商"**。调用方通常不关心具体是哪家，只想要"当前该用的那个模型"。

这样分层，和用户在界面上的心智模型是一致的：设置页里按服务商分组管理模型，输入框旁边的模型选择器按服务商分组列出模型（[第 06 章](06-settings.md)会做这个界面）。

### 模型的全局标识：`ModelId`

不同服务商可能有同名的模型，所以模型的全局标识是 `服务商/模型`，比如 `deepseek/deepseek-chat`、`mock/echo`。`ModelId` 是它的 record 形式，`parse` 和 `toString` 互为逆操作。

### `ChatRequest`：调用的输入

```java
public record ChatRequest(String systemPrompt, List<Message> messages, int maxOutputTokens)
```

把调用参数打包成一个 record，而不是让 `stream` 方法有一长串参数。以后加参数（[第 08 章](08-tools.md)加工具列表）只改这个 record，不改接口签名。

**注意里面没有模型名。** 模型名在 `open(model)` 时就绑定了。

**系统提示词单独一个字段**，不算一条消息。系统提示词是 Harness 每次调用前现场组装的（[第 12 章](12-prompt-memory-todo.md)），而 `messages` 是对话历史。把它们分开，调用方不会不小心把系统提示词存进历史里。

### `ConfigurationException`

`open` 一个不存在的模型、服务商缺 Key 时抛这个异常。它和 `ChatException` 的区别：

- `ConfigurationException`：**配置问题**，用户需要去改设置。映射为 HTTP 422。
- `ChatException`：**调用问题**，网络、服务端出错。映射为 HTTP 502。

它放在 `api` 的 `kernel` 包里，因为将来插件读配置出错也用它，不只是模型。

### Mock 模型

Mock 模型 `mock/echo` 不联网，把用户最后一句话复述回去，按每 3 个字一段、每段间隔 15 毫秒吐出来，模拟真实的流式输出。

它的价值远不止"没 Key 时能玩"：

- **开发界面时不花钱、不受网络影响。**
- **自动化测试可以用它**，结果是确定的。
- **它是接口设计的第一个检验**：如果加一个新实现需要改调用方的代码，说明接口没设计好。

[第 08 章](08-tools.md)加工具时，Mock 会升级成"按关键词决定调用哪个工具"的演示模型，没有 Key 也能看到完整的工具调用过程。

### 默认模型的选择

`ModelCatalog.defaultModel()`：在所有**可用的**服务商里选第一个，并且 **Mock 排在最后**。效果是：配置了 DeepSeek 的 Key 就用 DeepSeek，没配置就自动退回 Mock。[第 06 章](06-settings.md)会加上"用户选择的模型"优先。

### 组装

现在还没有插件系统，组装工作由 Spring 的配置类 `ModelConfiguration` 完成：创建一个共用的 `HttpClient`，用 `application.yaml` 里的地址和模型名构造 DeepSeek 服务商，再加上 Mock，交给 `ProviderModelCatalog`。[第 05 章](05-plugin-kernel.md)会把这件事交给插件系统。

## 跟着写

### 1. Maven 模块

父工程 `pom.xml`：`<modules>` 加上两个新模块，`<dependencyManagement>` 加上它们的版本（这样子模块之间引用时不用写版本号）：

```diff
--- a/pom.xml
+++ b/pom.xml
@@ -10,7 +10,10 @@
     <packaging>pom</packaging>
     <name>LiHarness</name>
 
+    <!-- 依赖方向：server → plugins → api。插件只能看到 api -->
     <modules>
+        <module>backend/liharness-api</module>
+        <module>backend/liharness-plugins</module>
         <module>backend/liharness-server</module>
     </modules>
 
@@ -22,13 +25,23 @@
 
     <dependencyManagement>
         <dependencies>
-            <!-- 借用 Spring Boot 的版本清单统一管理第三方依赖的版本 -->
+            <!-- 只借用 Spring Boot 的版本清单统一管理 Jackson、SnakeYAML、JUnit 的版本，不会因此引入 Spring -->
             <dependency>
                 <groupId>org.springframework.boot</groupId>
                 <artifactId>spring-boot-dependencies</artifactId>
                 <version>${spring-boot.version}</version>
                 <type>pom</type>
                 <scope>import</scope>
+            </dependency>
+            <dependency>
+                <groupId>com.pubbge.liharness</groupId>
+                <artifactId>liharness-api</artifactId>
+                <version>${project.version}</version>
+            </dependency>
+            <dependency>
+                <groupId>com.pubbge.liharness</groupId>
+                <artifactId>liharness-plugins</artifactId>
+                <version>${project.version}</version>
             </dependency>
         </dependencies>
     </dependencyManagement>
@@ -58,6 +71,31 @@
                     <artifactId>spring-boot-maven-plugin</artifactId>
                     <version>${spring-boot.version}</version>
                 </plugin>
+                <!-- 纯 Java 模块声明这个插件即可启用检查：一旦依赖了 Spring，构建失败 -->
+                <plugin>
+                    <groupId>org.apache.maven.plugins</groupId>
+                    <artifactId>maven-enforcer-plugin</artifactId>
+                    <version>3.5.0</version>
+                    <executions>
+                        <execution>
+                            <id>no-spring</id>
+                            <goals>
+                                <goal>enforce</goal>
+                            </goals>
+                            <configuration>
+                                <rules>
+                                    <bannedDependencies>
+                                        <excludes>
+                                            <exclude>org.springframework</exclude>
+                                            <exclude>org.springframework.*</exclude>
+                                        </excludes>
+                                        <message>${project.artifactId} 必须保持纯 Java，不能依赖 Spring</message>
+                                    </bannedDependencies>
+                                </rules>
+                            </configuration>
+                        </execution>
+                    </executions>
+                </plugin>
             </plugins>
         </pluginManagement>
     </build>
```

`backend/liharness-api/pom.xml`（新文件）。只有一个测试依赖 JUnit，以及 enforcer 插件：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.pubbge.liharness</groupId>
        <artifactId>liharness-parent</artifactId>
        <version>0.1.0-SNAPSHOT</version>
        <relativePath>../../pom.xml</relativePath>
    </parent>

    <artifactId>liharness-api</artifactId>
    <name>LiHarness API</name>
    <description>插件与内核之间的契约。只依赖 JDK。</description>

    <dependencies>
        <dependency>
            <groupId>org.junit.jupiter</groupId>
            <artifactId>junit-jupiter</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-enforcer-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
</project>
```

`backend/liharness-plugins/pom.xml`（新文件）：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>

    <parent>
        <groupId>com.pubbge.liharness</groupId>
        <artifactId>liharness-parent</artifactId>
        <version>0.1.0-SNAPSHOT</version>
        <relativePath>../../pom.xml</relativePath>
    </parent>

    <artifactId>liharness-plugins</artifactId>
    <name>LiHarness Plugins</name>
    <description>随应用发布的内置插件。只依赖 api。</description>

    <dependencies>
        <dependency>
            <groupId>com.pubbge.liharness</groupId>
            <artifactId>liharness-api</artifactId>
        </dependency>
        <dependency>
            <groupId>com.fasterxml.jackson.core</groupId>
            <artifactId>jackson-databind</artifactId>
        </dependency>
        <dependency>
            <groupId>org.junit.jupiter</groupId>
            <artifactId>junit-jupiter</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <plugins>
            <plugin>
                <groupId>org.apache.maven.plugins</groupId>
                <artifactId>maven-enforcer-plugin</artifactId>
            </plugin>
        </plugins>
    </build>
</project>
```

`backend/liharness-server/pom.xml`：加上对 plugins 的依赖（api 通过 plugins 间接依赖进来）：

```diff
--- a/backend/liharness-server/pom.xml
+++ b/backend/liharness-server/pom.xml
@@ -13,9 +13,13 @@
 
     <artifactId>liharness-server</artifactId>
     <name>LiHarness Server</name>
-    <description>Spring Boot 应用：HTTP 接口与进程生命周期。</description>
+    <description>Spring Boot 应用：组装模型服务商、HTTP 接口与进程生命周期。</description>
 
     <dependencies>
+        <dependency>
+            <groupId>com.pubbge.liharness</groupId>
+            <artifactId>liharness-plugins</artifactId>
+        </dependency>
         <dependency>
             <groupId>org.springframework.boot</groupId>
             <artifactId>spring-boot-starter-web</artifactId>
```

### 2. `liharness-api`：从 server 搬过来的类

把 server 里 `llm` 包的全部类（`ChatChunk`、`ChatException`、`ChatResponse`、`ChatStream`、`FinishReason`、`Message`、`ResponseAccumulator`、`Role`、`TokenUsage`）移动到 `backend/liharness-api/src/main/java/com/pubbge/liharness/llm/`，**只改包名**：

```java
package com.pubbge.liharness.llm;
```

IDEA 里可以直接拖动或者用 Refactor → Move，它会自动更新引用。包名从 `com.pubbge.liharness.server.llm` 变成了 `com.pubbge.liharness.llm`：这些类不再属于 server，是整个项目的公共语言。

### 3. `liharness-api`：新的类

#### `kernel/ConfigurationException`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ConfigurationException.java
package com.pubbge.liharness.kernel;

/** 配置缺失或错误。消息面向用户，应当说明哪里错了、怎么改。 */
public final class ConfigurationException extends RuntimeException {

    public ConfigurationException(String message) {
        super(message);
    }

    public ConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
```

#### `llm/ModelId`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelId.java
package com.pubbge.liharness.llm;

import java.util.Objects;

/** 模型的全局标识，文本形式为 {@code 服务商/模型}，例如 {@code deepseek/deepseek-v4}。 */
public record ModelId(String provider, String model) {

    public ModelId {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(model, "model");
    }

    /**
     * @throws IllegalArgumentException 不是 {@code 服务商/模型} 的形式
     */
    public static ModelId parse(String text) {
        int slash = text == null ? -1 : text.indexOf('/');
        if (slash <= 0 || slash == text.length() - 1) {
            throw new IllegalArgumentException("模型标识应为 服务商/模型：" + text);
        }
        return new ModelId(text.substring(0, slash), text.substring(slash + 1));
    }

    @Override
    public String toString() {
        return provider + "/" + model;
    }
}
```

`parse` 用第一个 `/` 分割：模型名本身可能带斜杠（比如 OpenRouter 上的 `anthropic/claude-3.5-sonnet`，完整 id 是 `openrouter/anthropic/claude-3.5-sonnet`），服务商名不会有。`slash <= 0` 排除了以 `/` 开头，`slash == text.length() - 1` 排除了以 `/` 结尾。

#### `llm/ModelInfo`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelInfo.java
package com.pubbge.liharness.llm;

/**
 * 服务商下的一个模型。
 *
 * @param name            发给服务端的模型名
 * @param displayName     界面上显示的名字
 * @param contextWindow   上下文窗口（token）
 * @param maxOutputTokens 单次调用的输出上限（token）
 */
public record ModelInfo(String name, String displayName, int contextWindow, int maxOutputTokens) {
}
```

`contextWindow` 和 `maxOutputTokens` 现在只有 `maxOutputTokens` 用到（填进请求的 `max_tokens`）。`contextWindow` 到[第 14 章](14-compaction.md)做上下文压缩时有用。

#### `llm/ChatRequest`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ChatRequest.java
package com.pubbge.liharness.llm;

import java.util.List;
import java.util.Objects;

/** 一次模型调用的输入。不包含模型名：{@link ChatModel} 实例已经绑定到具体模型。 */
public record ChatRequest(String systemPrompt, List<Message> messages, int maxOutputTokens) {

    public ChatRequest {
        systemPrompt = systemPrompt == null ? "" : systemPrompt;
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens 必须为正数");
        }
    }
}
```

`List.copyOf` 做防御性复制：调用方之后修改自己的列表，不会影响已经创建的请求。它同时拒绝 null 元素，返回的列表不可修改。

#### `llm/ChatModel`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ChatModel.java
package com.pubbge.liharness.llm;

/** 绑定到某个具体模型的对话接口。实现应当是线程安全的，可以并发发起多次调用。 */
public interface ChatModel {

    /**
     * 发起一次调用并返回响应流。连接建立失败时直接抛出，建立之后的失败从流中抛出。
     *
     * @throws ChatException 调用失败
     */
    ChatStream stream(ChatRequest request);
}
```

#### `llm/ModelProvider`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelProvider.java
package com.pubbge.liharness.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.util.List;
import java.util.Optional;

/** 一个模型服务商。{@link #name()} 即 {@link ModelId#provider()}。 */
public interface ModelProvider {

    String name();

    String displayName();

    List<ModelInfo> models();

    /** 不能调用的原因，例如还没有填写 API Key；可以调用时为 empty。 */
    Optional<String> unavailableReason();

    /**
     * @throws ConfigurationException 模型不存在或服务商不可用
     */
    ChatModel open(String model);
}
```

`unavailableReason()` 返回 `Optional<String>` 而不是 `boolean isAvailable()`：界面上要告诉用户**为什么**不能用（"还没有填写 API Key"），一个布尔值不够。

#### `llm/ResolvedModel`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ResolvedModel.java
package com.pubbge.liharness.llm;

/** 解析完成、可以直接调用的模型。 */
public record ResolvedModel(ModelId id, ModelInfo info, ChatModel model) {
}
```

解析的结果把三样东西放在一起：标识（用于显示和记录）、信息（上下文窗口、输出上限）、可调用的模型。调用方一次拿全。

#### `llm/ModelCatalog`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelCatalog.java
package com.pubbge.liharness.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.util.List;

/** 汇总所有模型服务商，把 {@link ModelId} 解析成可调用的模型。 */
public interface ModelCatalog {

    List<ModelProvider> providers();

    /**
     * 当前使用的模型：第一个可用服务商的第一个模型，Mock 排在最后。
     *
     * @throws ConfigurationException 没有任何可用的模型
     */
    ModelId defaultModel();

    /**
     * @throws ConfigurationException 服务商或模型不存在，或服务商不可用
     */
    ResolvedModel resolve(ModelId id);
}
```

#### `llm/Tokens`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/Tokens.java
package com.pubbge.liharness.llm;

/**
 * token 数估算：中日韩字符按一字一个 token，其余按四个字符一个 token。
 * 与真实分词有出入，只用于展示上下文构成和决定何时压缩，不用于计费。
 */
public final class Tokens {

    private Tokens() {
    }

    public static long estimate(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        long wide = 0;
        long other = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isWide(cp)) {
                wide++;
            } else {
                other++;
            }
            i += Character.charCount(cp);
        }
        return wide + (other + 3) / 4;
    }

    private static boolean isWide(int cp) {
        return (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3000 && cp <= 0x303F) || (cp >= 0xFF00 && cp <= 0xFFEF);
    }
}
```

粗略估算一段文字有多少 token，Mock 模型用它编造"用量"。规则是：中日韩字符一字一个 token，其他字符四个一个 token。真实的分词器结果会有出入，但用于展示和估算足够了，而且不需要引入任何分词库。

`codePointAt` 和 `Character.charCount`：Java 的 `char` 是 16 位的，emoji 等字符要两个 `char` 表示。按码点遍历才不会把一个字符算成两个。

### 4. `liharness-plugins`：OpenAI 兼容服务

把 server 里的 `OpenAiChatStream` 移到 `backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/`，改包名和 import（`server.llm` → `llm`）。`OpenAiProperties` 留在 server（下面会改），其余的类按下面重写。

#### `OpenAiSettings`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiSettings.java
package com.pubbge.liharness.plugins.openai;

import java.util.List;

/**
 * OpenAI 兼容服务商的配置。API Key 不在这里，由 {@link Provider#apiKeyEnv()} 指定的环境变量提供。
 *
 * @param reasoningEffort 推理强度：minimal、low、medium、high；为空时请求里不带这个字段
 */
public record OpenAiSettings(String reasoningEffort, List<Provider> providers) {

    /** 预置的服务商，设置好环境变量就能用。 */
    public static final OpenAiSettings PRESET = new OpenAiSettings(null, List.of(
        new Provider("deepseek", "DeepSeek", "https://api.deepseek.com", null, true, "DEEPSEEK_API_KEY",
            List.of("deepseek-chat", "deepseek-reasoner"))));

    public OpenAiSettings {
        providers = providers == null ? List.of() : List.copyOf(providers);
        reasoningEffort = reasoningEffort == null || reasoningEffort.isBlank() ? null : reasoningEffort.strip();
    }

    /**
     * @param id          即 {@code ModelId} 的服务商部分，只能包含字母、数字、短横线和下划线
     * @param baseUrl     接口根地址，版本前缀（如 /v1）写在这里
     * @param endpoint    拼在 baseUrl 之后的路径，为空时是 {@code /chat/completions}
     * @param requiresKey 为 null 时视为需要
     * @param apiKeyEnv   凭据文件中没有 Key 时读取的环境变量，可以为 null
     */
    public record Provider(String id, String name, String baseUrl, String endpoint, Boolean requiresKey,
            String apiKeyEnv, List<String> models) {

        public static final String DEFAULT_ENDPOINT = "/chat/completions";

        public Provider {
            models = models == null ? List.of() : List.copyOf(models);
        }

        public String displayName() {
            return name == null || name.isBlank() ? id : name;
        }

        public boolean keyRequired() {
            return requiresKey == null || requiresKey;
        }

        public String endpointPath() {
            return endpoint == null || endpoint.isBlank() ? DEFAULT_ENDPOINT : endpoint.strip();
        }
    }
}
```

描述一家 OpenAI 兼容服务商需要的全部信息。几点设计：

- **`apiKeyEnv` 而不是 `apiKey`**：配置里只写"Key 在哪个环境变量里"，Key 本身不出现在任何配置对象里。
- **`endpoint` 单独一个字段**：绝大多数服务是 `{baseUrl}/chat/completions`，但也有例外（比如某些代理把路径改了）。默认值写在 `endpointPath()` 里，配置时可以不填。
- **`requiresKey` 是 `Boolean` 而不是 `boolean`**：配置里没写时是 null，`keyRequired()` 把 null 当作 true。本地的 Ollama 不需要 Key，可以显式写 `false`。
- **`PRESET`**：预置的 DeepSeek，第 [05](05-plugin-kernel.md)、[06](06-settings.md) 章会用到。
- `reasoningEffort`（推理强度）现在还用不到，[第 06 章](06-settings.md)接上。

#### `OpenAiRequests`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiRequests.java
package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;

/** 把 {@link ChatRequest} 转成 Chat Completions 的请求体。 */
final class OpenAiRequests {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpenAiRequests() {
    }

    static String body(String model, ChatRequest request) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", model);
        body.put("stream", true);
        body.putObject("stream_options").put("include_usage", true);
        body.put("max_tokens", request.maxOutputTokens());
        ArrayNode messages = body.putArray("messages");
        if (!request.systemPrompt().isEmpty()) {
            messages.addObject().put("role", "system").put("content", request.systemPrompt());
        }
        request.messages().forEach(message -> addMessage(messages, message));
        return body.toString();
    }

    private static void addMessage(ArrayNode messages, Message message) {
        ObjectNode node = messages.addObject();
        switch (message.role()) {
            case USER -> node.put("role", "user").put("content", message.text());
            case ASSISTANT -> node.put("role", "assistant").put("content", message.text());
        }
    }
}
```

输入从 `List<Message>` 变成 `ChatRequest`，多了两样：

- `max_tokens`：输出上限。不传的话不同服务的默认值差别很大，有的很小，回答会莫名其妙被截断。
- 系统提示词：非空时作为第一条 `role: system` 的消息。现在传的都是空字符串，[第 12 章](12-prompt-memory-todo.md)开始有内容。

消息的转换拆到 `addMessage` 方法里，[第 08 章](08-tools.md)要给它加工具相关的分支。

#### `OpenAiChatModel`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiChatModel.java
package com.pubbge.liharness.plugins.openai;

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

/** 以流式方式调用 OpenAI 兼容的 Chat Completions 接口。线程安全。 */
final class OpenAiChatModel implements ChatModel {

    /** 等待响应头的上限。慢模型生成第一个字之前可能要想很久，所以留得比较宽。 */
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);

    private final HttpClient http;
    private final URI endpoint;
    private final String apiKey;
    private final String model;

    OpenAiChatModel(HttpClient http, URI endpoint, String apiKey, String model) {
        this.http = http;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
        this.model = model;
    }

    @Override
    public ChatStream stream(ChatRequest request) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
            .timeout(RESPONSE_TIMEOUT)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(model, request)));
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        HttpResponse<InputStream> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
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

- 实现 `ChatModel` 接口，**类和构造器都是包内可见的**：外面只能通过 `ModelProvider.open` 拿到它。
- 不再自己读配置、检查 Key。它创建时就拿到了确定的地址、Key 和模型名，只负责发请求。检查 Key 是服务商的事（见下面）。
- `HttpClient` 从外面传进来，所有模型共用一个。
- `apiKey` 可以为 null（不需要 Key 的服务），这时不加 `Authorization` 头。

#### `OpenAiCompatibleProvider`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiCompatibleProvider.java
package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** 一个兼容 OpenAI 接口的服务商。API Key 每次 {@link #open} 时从环境变量现取。 */
public final class OpenAiCompatibleProvider implements ModelProvider {

    static final int CONTEXT_WINDOW = 128_000;
    static final int MAX_OUTPUT_TOKENS = 8_192;

    private final OpenAiSettings.Provider settings;
    private final Function<String, String> environment;
    private final HttpClient http;

    public OpenAiCompatibleProvider(OpenAiSettings.Provider settings, Function<String, String> environment, HttpClient http) {
        this.settings = settings;
        this.environment = environment;
        this.http = http;
    }

    @Override
    public String name() {
        return settings.id();
    }

    @Override
    public String displayName() {
        return settings.displayName();
    }

    @Override
    public List<ModelInfo> models() {
        return settings.models().stream()
            .map(model -> new ModelInfo(model, model, CONTEXT_WINDOW, MAX_OUTPUT_TOKENS))
            .toList();
    }

    @Override
    public Optional<String> unavailableReason() {
        try {
            endpoint();
        } catch (ConfigurationException e) {
            return Optional.of(e.getMessage());
        }
        if (settings.keyRequired() && apiKey().isEmpty()) {
            return Optional.of("还没有填写 API Key");
        }
        if (settings.models().isEmpty()) {
            return Optional.of("还没有填写模型");
        }
        return Optional.empty();
    }

    @Override
    public ChatModel open(String model) {
        unavailableReason().ifPresent(reason -> {
            throw new ConfigurationException(displayName() + "：" + reason);
        });
        if (!settings.models().contains(model)) {
            throw new ConfigurationException(displayName() + " 下没有模型 " + model);
        }
        return new OpenAiChatModel(http, endpoint(), apiKey().orElse(null), model);
    }

    /** API Key：从 apiKeyEnv 指定的环境变量读取。 */
    Optional<String> apiKey() {
        if (settings.apiKeyEnv() == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(environment.apply(settings.apiKeyEnv())).filter(key -> !key.isBlank());
    }

    /** baseUrl 与 endpoint 拼成的请求地址；baseUrl 已经以 endpoint 结尾时不重复拼接。 */
    URI endpoint() {
        String base = settings.baseUrl() == null ? "" : settings.baseUrl().strip().replaceAll("/+$", "");
        String path = settings.endpointPath();
        String url = base.endsWith(path) ? base : base + (path.startsWith("/") ? path : "/" + path);
        try {
            URI uri = URI.create(url);
            if (uri.getHost() == null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
                throw new IllegalArgumentException();
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("接口地址要以 http:// 或 https:// 开头：" + settings.baseUrl());
        }
    }
}
```

**`environment` 是一个 `Function<String, String>`，而不是直接调用 `System.getenv`。** 组装时传入 `System::getenv`，测试时可以传一个 Map 的 `get`。这是让代码可测试的常见手法：把对外部世界的访问变成参数。

**Key 每次 `open` 时现取**，不在构造时读好存起来。这样以后用户在界面上改了 Key（[第 06 章](06-settings.md)），不需要重建服务商。

**`unavailableReason()` 依次检查**：地址格式对不对、需要 Key 时有没有 Key、有没有填模型。界面上显示的是第一个问题。

**`endpoint()` 拼接地址时做了容错**：

- 去掉 `baseUrl` 末尾的斜杠，避免 `https://api.deepseek.com//chat/completions`。
- 如果用户把完整地址（已经以 `/chat/completions` 结尾）填进了 `baseUrl`，不再重复拼接。这是很常见的填写错误。
- 只接受 `http` 和 `https`，并且必须有主机名。`URI.create("api.deepseek.com")` 不会报错，但它的 scheme 和 host 都是 null，发请求时才会失败，错误信息也难懂。

`CONTEXT_WINDOW` 和 `MAX_OUTPUT_TOKENS` 是所有模型共用的保守值。OpenAI 兼容接口没有标准的方式查询模型的这些参数。

这个类是 `public` 的，构造器也是：现在 server 要直接创建它。[第 05 章](05-plugin-kernel.md)有了插件之后，会改回包内可见。

### 5. `liharness-plugins`：Mock 模型

#### `MockModelProvider`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mock/MockModelProvider.java
package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import java.util.List;
import java.util.Optional;

/** 只有一个模型 {@code mock/echo} 的服务商，永远可用。 */
public final class MockModelProvider implements ModelProvider {

    static final ModelInfo ECHO = new ModelInfo("echo", "Mock 演示", 128_000, 8_192);

    @Override
    public String name() {
        return "mock";
    }

    @Override
    public String displayName() {
        return "Mock（不联网）";
    }

    @Override
    public List<ModelInfo> models() {
        return List.of(ECHO);
    }

    @Override
    public Optional<String> unavailableReason() {
        return Optional.empty();
    }

    @Override
    public ChatModel open(String model) {
        if (!ECHO.name().equals(model)) {
            throw new ConfigurationException("Mock 只有模型 " + ECHO.name());
        }
        return new MockChatModel();
    }
}
```

`unavailableReason()` 永远是 empty：Mock 永远可用，这是它作为兜底的前提。

#### `ScriptedStream`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mock/ScriptedStream.java
package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatException;
import com.pubbge.liharness.llm.ChatStream;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/** 按固定间隔逐个吐出预先准备好的片段，模拟网络流式输出。 */
final class ScriptedStream implements ChatStream {

    private final Iterator<ChatChunk> chunks;
    private final long delayMillis;

    ScriptedStream(List<ChatChunk> chunks, long delayMillis) {
        this.chunks = List.copyOf(chunks).iterator();
        this.delayMillis = delayMillis;
    }

    @Override
    public Optional<ChatChunk> next() {
        if (!chunks.hasNext()) {
            return Optional.empty();
        }
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ChatException("调用被中断", e);
        }
        return Optional.of(chunks.next());
    }

    @Override
    public void close() {
    }
}
```

一个通用的"按脚本输出"的流：构造时给定全部片段，每次 `next()` 等一会儿再返回下一个。`List.copyOf(chunks).iterator()` 先复制再迭代，外部修改原列表不会影响它。

#### `MockChatModel`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mock/MockChatModel.java
package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.ChatStream;
import com.pubbge.liharness.llm.FinishReason;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.Role;
import com.pubbge.liharness.llm.TokenUsage;
import com.pubbge.liharness.llm.Tokens;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 不联网的演示模型：把用户最后一句话复述回去，并以流式片段逐段返回。
 * 协议是真的，智能是演的，用来在没有 API Key 时观察完整的调用过程。
 */
final class MockChatModel implements ChatModel {

    private static final long CHUNK_DELAY_MILLIS = 15;

    @Override
    public ChatStream stream(ChatRequest request) {
        String input = lastUserMessage(request.messages());
        String answer = chat(input);
        long promptTokens = request.messages().stream().mapToLong(m -> Tokens.estimate(m.text())).sum()
            + Tokens.estimate(request.systemPrompt());
        List<ChatChunk> chunks = new ArrayList<>();
        for (int i = 0; i < answer.length(); i += 3) {
            chunks.add(new ChatChunk.TextDelta(answer.substring(i, Math.min(answer.length(), i + 3))));
        }
        chunks.add(new ChatChunk.Finished(FinishReason.END_TURN, new TokenUsage(promptTokens, Tokens.estimate(answer))));
        return new ScriptedStream(chunks, CHUNK_DELAY_MILLIS);
    }

    private static String chat(String input) {
        if (input.isBlank()) {
            return "（Mock 模型）请输入内容。";
        }
        if (input.contains("你是谁")) {
            return "（Mock 模型）我是不联网的演示模型：协议是真的，智能是演的。设置好 API Key 后即可换成真实模型。";
        }
        return "（Mock 模型）已收到：" + abbreviate(input, 60) + "。当前是演示模式（现在是 "
            + LocalTime.now().truncatedTo(ChronoUnit.MINUTES) + "）。";
    }

    private static String lastUserMessage(List<Message> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).role() == Role.USER) {
                return messages.get(i).text();
            }
        }
        return "";
    }

    private static String abbreviate(String text, int length) {
        String line = text.strip();
        return line.length() > length ? line.substring(0, length) + "…" : line;
    }
}
```

- 找到最后一条用户消息，生成回答，切成 3 个字一段。
- 用量用 `Tokens.estimate` 估算，让界面上的数字看起来合理。
- 一定以 `Finished` 结束，遵守 `ChatStream` 的约定。
- 回答里带上当前时间，这样连续问同一句话时能看出每次都是新生成的。

### 6. `liharness-server`：组装

删掉 server 里的 `llm` 和 `openai` 两个包，然后新建 `llm` 包放下面三个类（这个包只负责组装，[第 05 章](05-plugin-kernel.md)会消失）。

#### `OpenAiProperties`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/OpenAiProperties.java
package com.pubbge.liharness.server.llm;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 预置的 DeepSeek 服务商的地址和模型，前缀 {@code liharness.openai}。API Key 从环境变量 DEEPSEEK_API_KEY 读取。
 *
 * @param baseUrl 接口根地址，版本前缀（如 /v1）写在这里
 * @param models  可用的模型名
 */
@ConfigurationProperties("liharness.openai")
public record OpenAiProperties(String baseUrl, List<String> models) {
}
```

`application.yaml` 里 `openai` 这一节改成：

```yaml
  openai:
    base-url: https://api.deepseek.com
    models: [deepseek-chat, deepseek-reasoner]
```

Key 不再通过 yaml 中转，由服务商直接读环境变量。

#### `ProviderModelCatalog`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/ProviderModelCatalog.java
package com.pubbge.liharness.server.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.llm.ResolvedModel;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** 汇总一组固定的服务商。 */
public final class ProviderModelCatalog implements ModelCatalog {

    /** 不联网的演示服务商。只在没有其他可用模型时作为兜底。 */
    static final String FALLBACK_PROVIDER = "mock";

    private final List<ModelProvider> providers;

    public ProviderModelCatalog(List<ModelProvider> providers) {
        this.providers = List.copyOf(providers);
    }

    @Override
    public List<ModelProvider> providers() {
        return providers;
    }

    @Override
    public ModelId defaultModel() {
        return providers.stream()
            .filter(p -> p.unavailableReason().isEmpty() && !p.models().isEmpty())
            .sorted(Comparator.comparing(p -> p.name().equals(FALLBACK_PROVIDER)))
            .findFirst()
            .map(p -> new ModelId(p.name(), p.models().get(0).name()))
            .orElseThrow(() -> new ConfigurationException("没有可用的模型"));
    }

    @Override
    public ResolvedModel resolve(ModelId id) {
        problemWith(id).ifPresent(problem -> {
            throw new ConfigurationException(problem);
        });
        ModelProvider provider = find(id.provider()).orElseThrow();
        ModelInfo info = provider.models().stream().filter(m -> m.name().equals(id.model())).findFirst().orElseThrow();
        return new ResolvedModel(id, info, provider.open(id.model()));
    }

    private Optional<ModelProvider> find(String name) {
        return providers.stream().filter(p -> p.name().equals(name)).findFirst();
    }

    private Optional<String> problemWith(ModelId id) {
        Optional<ModelProvider> provider = find(id.provider());
        if (provider.isEmpty()) {
            return Optional.of("没有名为 " + id.provider() + " 的模型服务商");
        }
        Optional<String> unavailable = provider.get().unavailableReason();
        if (unavailable.isPresent()) {
            return Optional.of(provider.get().displayName() + "：" + unavailable.get());
        }
        boolean known = provider.get().models().stream().anyMatch(m -> m.name().equals(id.model()));
        return known ? Optional.empty() : Optional.of(provider.get().displayName() + " 下没有模型 " + id.model());
    }
}
```

**`defaultModel()` 的排序技巧**：`Comparator.comparing(p -> p.name().equals("mock"))` 按布尔值排序，`false` 排在 `true` 前面，于是 Mock 被排到最后，其余服务商保持原有顺序（`sorted` 是稳定排序）。

**`resolve()` 先检查再取**：`problemWith` 把所有可能的问题（服务商不存在、不可用、模型不存在）转成一句给用户看的话。检查通过后的 `orElseThrow()` 不会真的抛出。

#### `ModelConfiguration`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/llm/ModelConfiguration.java
package com.pubbge.liharness.server.llm;

import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.plugins.mock.MockModelProvider;
import com.pubbge.liharness.plugins.openai.OpenAiCompatibleProvider;
import com.pubbge.liharness.plugins.openai.OpenAiSettings;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 组装模型服务商：预置的 DeepSeek 和不联网的 Mock。 */
@Configuration(proxyBeanMethods = false)
class ModelConfiguration {

    @Bean
    ModelCatalog modelCatalog(OpenAiProperties properties) {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        OpenAiSettings.Provider deepseek = new OpenAiSettings.Provider("deepseek", "DeepSeek", properties.baseUrl(), null,
            true, "DEEPSEEK_API_KEY", properties.models());
        return new ProviderModelCatalog(List.of(
            new OpenAiCompatibleProvider(deepseek, System::getenv, http),
            new MockModelProvider()));
    }
}
```

整个应用里只有这一个地方知道"有哪些具体的服务商"。

### 7. `ChatController` 与 `ApiExceptionHandler`

`ChatController` 从依赖 `OpenAiChatModel` 改成依赖 `ModelCatalog`，`done` 事件多带一个模型标识：

```diff
--- a/backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ChatController.java
+++ b/backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ChatController.java
@@ -1,13 +1,15 @@
 package com.pubbge.liharness.server.web;
 
-import com.pubbge.liharness.server.llm.ChatChunk;
-import com.pubbge.liharness.server.llm.ChatException;
-import com.pubbge.liharness.server.llm.ChatResponse;
-import com.pubbge.liharness.server.llm.ChatStream;
-import com.pubbge.liharness.server.llm.FinishReason;
-import com.pubbge.liharness.server.llm.Message;
-import com.pubbge.liharness.server.llm.TokenUsage;
-import com.pubbge.liharness.server.openai.OpenAiChatModel;
+import com.pubbge.liharness.llm.ChatChunk;
+import com.pubbge.liharness.llm.ChatException;
+import com.pubbge.liharness.llm.ChatRequest;
+import com.pubbge.liharness.llm.ChatResponse;
+import com.pubbge.liharness.llm.ChatStream;
+import com.pubbge.liharness.llm.FinishReason;
+import com.pubbge.liharness.llm.Message;
+import com.pubbge.liharness.llm.ModelCatalog;
+import com.pubbge.liharness.llm.ResolvedModel;
+import com.pubbge.liharness.llm.TokenUsage;
 import java.io.IOException;
 import java.io.UncheckedIOException;
 import java.util.ArrayList;
@@ -21,34 +23,37 @@
 import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
 
 /**
- * 把前端传来的整段对话发给模型，以 SSE 逐段推回回答。后端不保存对话。
+ * 把前端传来的整段对话发给当前模型，以 SSE 逐段推回回答。后端不保存对话。
  *
  * <p>事件：{@code delta} 正文片段，{@code reasoning} 思考过程片段，{@code done} 结束（带用量），{@code error} 失败。
  */
 @RestController
 class ChatController {
 
-    private final OpenAiChatModel model;
+    private final ModelCatalog models;
     private final ExecutorService executor;
 
-    ChatController(OpenAiChatModel model, ExecutorService turnExecutor) {
-        this.model = model;
+    ChatController(ModelCatalog models, ExecutorService turnExecutor) {
+        this.models = models;
         this.executor = turnExecutor;
     }
 
     /**
-     * 对话为空或最后一条不是用户消息返回 400；连接模型失败返回 502。连接成功之后的失败以 error 事件推送。
+     * 对话为空或最后一条不是用户消息返回 400；没有可用模型返回 422；连接模型失败返回 502。
+     * 连接成功之后的失败以 error 事件推送。
      */
     @PostMapping("/api/chat")
     SseEmitter chat(@RequestBody Conversation request) {
-        ChatStream stream = model.stream(toMessages(request));
+        List<Message> messages = toMessages(request);
+        ResolvedModel model = models.resolve(models.defaultModel());
+        ChatStream stream = model.model().stream(new ChatRequest("", messages, model.info().maxOutputTokens()));
         SseEmitter emitter = new SseEmitter(0L);
-        executor.execute(() -> forward(stream, emitter));
+        executor.execute(() -> forward(stream, model.id().toString(), emitter));
         return emitter;
     }
 
     /** 在回合线程上读完模型的流，逐段发给前端。前端断开时发送失败，流随之关闭。 */
-    private static void forward(ChatStream stream, SseEmitter emitter) {
+    private static void forward(ChatStream stream, String model, SseEmitter emitter) {
         try {
             ChatResponse response = stream.collect(chunk -> {
                 if (chunk instanceof ChatChunk.TextDelta delta) {
@@ -57,7 +62,7 @@
                     send(emitter, "reasoning", Map.of("text", delta.text()));
                 }
             });
-            send(emitter, "done", new Done(response.finishReason(), response.usage()));
+            send(emitter, "done", new Done(model, response.finishReason(), response.usage()));
             emitter.complete();
         } catch (ChatException e) {
             try {
@@ -102,6 +107,6 @@
     record Conversation(List<Line> messages) {
     }
 
-    record Done(FinishReason finishReason, TokenUsage usage) {
+    record Done(String model, FinishReason finishReason, TokenUsage usage) {
     }
 }
```

`ApiExceptionHandler`：改 import，并加上 `ConfigurationException` → 422：

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ApiExceptionHandler.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatException;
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

    /** 配置缺失或错误，例如模型没有 API Key。 */
    @ExceptionHandler(ConfigurationException.class)
    ResponseEntity<Map<String, String>> configuration(ConfigurationException e) {
        return body(HttpStatus.UNPROCESSABLE_ENTITY, e.getMessage());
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

`desktop/src/api/types.ts`：`done` 事件多了 `model`。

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
  | { type: "done"; model: string; finishReason: FinishReason; usage: TokenUsage }
  | { type: "error"; message: string };
```

`desktop/src/Chat.tsx`：用量前面显示模型。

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
  model?: string;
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
          model: e.model,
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

```bash
./mvnw -q package -DskipTests
```

这次会编译三个模块。如果 api 或 plugins 里不小心 import 了 Spring 的类，编译会直接失败。

**不设 Key：**

```bash
unset DEEPSEEK_API_KEY
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev
```

```bash
curl -N http://127.0.0.1:8765/api/chat \
  -H "Authorization: Bearer dev-token" \
  -H "Accept: text/event-stream, application/json" \
  -H "Content-Type: application/json" \
  -d '{"messages":[{"role":"user","text":"你好"}]}'
```

最后一个事件是 `{"model":"mock/echo",...}`。

**设置 Key 后重启**，同样的请求最后一个事件是 `{"model":"deepseek/deepseek-chat",...}`。

**桌面应用**：不设 Key 启动，问任何问题都会得到 Mock 的复述，下面显示 `mock/echo`。

## 常见问题

**`Could not resolve dependencies ... liharness-api`。** 在根目录执行 `./mvnw package`，不要进到子模块目录里单独构建：子模块依赖的兄弟模块还没有安装到本地仓库。

**IDEA 里找不到新模块。** 在 Maven 面板里点刷新，重新导入工程。

## 小结

调用方现在只认识接口。新增一种模型服务，只需要在 plugins 里加一个 `ModelProvider` 实现，再在 `ModelConfiguration` 里登记一下。

但"在 `ModelConfiguration` 里登记"这一步还是要改 server 的代码，而且服务商一旦创建就不能变——[第 05 章](05-plugin-kernel.md)会引入插件系统解决它。在那之前，先处理两个更迫切的问题：怎么让回答停下来，以及出错时怎么告诉用户该怎么办。→ [第 04 章](04-cancel-and-errors.md)：取消与错误处理。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[02 流式输出](02-streaming.md) · 下一章：[04 取消与错误处理](04-cancel-and-errors.md)
<!-- nav:end -->
