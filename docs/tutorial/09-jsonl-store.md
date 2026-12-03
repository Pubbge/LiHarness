# 09 会话持久化：JSONL 文件

## 本章目标

把会话保存到磁盘，重启应用后会话都还在。

做完之后：聊几句，关掉应用再打开，左侧的会话列表、每个会话的完整对话（包括工具卡片和时序图）都还在。

这一章代码很少——[第 07 章](07-sessions.md)把"存储"设计成了一个可以替换的服务，现在只需要写一个新的存储插件，把它换进 `BuiltinPlugins`。这正是那次设计的回报。

## 设计

### 为什么是 JSONL

会话是一份只追加的事件日志，最自然的存储格式就是**每行一条记录的文本文件**，也就是 JSONL（JSON Lines）：

```
{"id":"48c3…","parentId":null,"createdAt":"2026-12-01T15:14:32Z"}
{"sequence":1,"at":"…","agent":"default","type":"TurnStarted","event":{"turnId":"…","agent":"default"}}
{"sequence":2,"at":"…","agent":null,"type":"UserMessage","event":{"text":"现在几点了？"}}
{"sequence":3,"at":"…","agent":"default","type":"ModelCalled","event":{…}}
```

和其他方案比较：

| 方案 | 优点 | 缺点 |
|---|---|---|
| **JSONL，每个会话一个文件** | 追加写，崩溃最多丢最后一行；人可以直接打开看；删除会话就是删除文件；零依赖 | 跨会话查询（比如全文搜索）要扫所有文件 |
| 一个大 JSON 文件 | 简单 | 每次追加都要重写整个文件，文件大了很慢，写到一半崩溃全部丢失 |
| SQLite / H2 | 查询能力强，事务 | 引入数据库依赖和表结构迁移；对"只追加的日志"来说大材小用 |

桌面应用的会话数量不大（几百个），每个会话几百条事件，JSONL 完全够用。以后真需要查询能力，再写一个 SQLite 的存储插件替换它，内核和其他插件都不用改。

### 文件格式

- 每个会话一个文件 `<会话 id>.jsonl`，放在插件的数据目录 `<数据目录>/plugins/jsonl-store/sessions/` 下。
- **第一行是会话元信息**（`SessionInfo`），之后每行一条事件。
- 每行事件带上 `type`（事件的类名），读取时据此选择要反序列化成哪个 record。

### 容错

- **写到一半的行**：进程在写入过程中崩溃，文件最后可能是半行 JSON。读取时解析失败的行**跳过并记录警告**，不让一行坏数据毁掉整个会话。
- **不认识的事件类型**：新版本的程序可能新增了事件类型，旧版本读到时跳过。反过来，旧文件里缺少新版本 record 的某些字段时，Jackson 会填 null，各个 record 的紧凑构造器里已经处理了 null。
- **未知字段**：关闭 `FAIL_ON_UNKNOWN_PROPERTIES`，新版本给事件加了字段，旧版本读取时忽略。

这就是[第 07 章](07-sessions.md)强调"事件格式尽早定下来、字段只增不改"的原因：文件一旦写到用户的磁盘上，就要一直能读回来。

### 什么时候读取

- **会话列表**：第一次访问时扫描目录，只读每个文件的**第一行**，缓存在内存里。启动时不需要解析全部事件。
- **会话内容**：第一次打开某个会话时才读取整个文件（`EventSourcedSessions` 会缓存加载过的会话）。

## 跟着写

### 1. `plugins/pom.xml`

加上 Jackson 的 Java 时间模块，用来序列化 `Instant` 和 `Duration`：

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
            <groupId>com.fasterxml.jackson.datatype</groupId>
            <artifactId>jackson-datatype-jsr310</artifactId>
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

### 2. `JsonlSessionStore`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/jsonlstore/JsonlSessionStore.java
package com.pubbge.liharness.plugins.jsonlstore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.SessionInfo;
import com.pubbge.liharness.session.SessionStore;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 每个会话一个 {@code <id>.jsonl} 文件：第一行是 {@link SessionInfo}，之后每行一条 {@link SessionEntry}。
 *
 * <p>只追加写入，进程崩溃最多丢失最后一行；读取时跳过无法解析的行（例如写了一半的行、新版本才有的事件类型）。
 * 会话元信息在首次访问时扫描目录加载，之后缓存在内存中。线程安全。
 */
final class JsonlSessionStore implements SessionStore {

    private static final System.Logger LOG = System.getLogger(JsonlSessionStore.class.getName());
    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .addModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
        .disable(SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();
    private static final Map<String, Class<?>> EVENT_TYPES = Arrays.stream(SessionEvent.class.getPermittedSubclasses())
        .collect(Collectors.toMap(Class::getSimpleName, Function.identity()));

    private final Path directory;
    private Map<String, SessionInfo> infos;

    JsonlSessionStore(Path directory) {
        this.directory = directory;
    }

    @Override
    public synchronized void create(SessionInfo info) {
        infos().put(info.id(), info);
        write(file(info.id()), MAPPER.valueToTree(info), StandardOpenOption.CREATE_NEW);
    }

    @Override
    public synchronized void append(SessionEntry entry) {
        if (!infos().containsKey(entry.sessionId())) {
            throw new IllegalArgumentException("会话 " + entry.sessionId() + " 不存在");
        }
        ObjectNode line = MAPPER.createObjectNode();
        line.put("sequence", entry.sequence());
        line.put("at", entry.at().toString());
        line.put("agent", entry.agent());
        line.put("type", entry.event().getClass().getSimpleName());
        line.set("event", MAPPER.valueToTree(entry.event()));
        write(file(entry.sessionId()), line, StandardOpenOption.APPEND);
    }

    @Override
    public synchronized List<SessionInfo> list() {
        return List.copyOf(infos().values());
    }

    @Override
    public synchronized List<SessionEntry> load(String sessionId) {
        Path file = file(sessionId);
        if (!infos().containsKey(sessionId) || !Files.exists(file)) {
            return List.of();
        }
        List<SessionEntry> entries = new ArrayList<>();
        try (Stream<String> lines = Files.lines(file, StandardCharsets.UTF_8)) {
            lines.skip(1).forEach(line -> parseEntry(sessionId, line).ifPresent(entries::add));
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取会话文件 " + file, e);
        }
        return entries;
    }

    @Override
    public synchronized void delete(String sessionId) {
        infos().remove(sessionId);
        try {
            Files.deleteIfExists(file(sessionId));
        } catch (IOException e) {
            throw new UncheckedIOException("无法删除会话文件 " + file(sessionId), e);
        }
    }

    private Map<String, SessionInfo> infos() {
        if (infos == null) {
            infos = new LinkedHashMap<>();
            if (Files.isDirectory(directory)) {
                try (Stream<Path> files = Files.list(directory)) {
                    files.filter(f -> f.getFileName().toString().endsWith(".jsonl")).sorted().forEach(this::readHeader);
                } catch (IOException e) {
                    throw new UncheckedIOException("无法读取会话目录 " + directory, e);
                }
            }
        }
        return infos;
    }

    private void readHeader(Path file) {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String first = reader.readLine();
            if (first != null) {
                SessionInfo info = MAPPER.readValue(first, SessionInfo.class);
                infos.put(info.id(), info);
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "跳过无法读取的会话文件 " + file + "：" + e.getMessage());
        }
    }

    private Optional<SessionEntry> parseEntry(String sessionId, String line) {
        try {
            JsonNode node = MAPPER.readTree(line);
            Class<?> type = EVENT_TYPES.get(node.path("type").asText());
            if (type == null) {
                return Optional.empty();
            }
            SessionEvent event = (SessionEvent) MAPPER.treeToValue(node.get("event"), type);
            String agent = node.hasNonNull("agent") ? node.get("agent").asText() : null;
            return Optional.of(new SessionEntry(sessionId, node.get("sequence").asLong(),
                Instant.parse(node.get("at").asText()), agent, event));
        } catch (JsonProcessingException | RuntimeException e) {
            LOG.log(Level.WARNING, "跳过会话 " + sessionId + " 中无法解析的一行：" + e.getMessage());
            return Optional.empty();
        }
    }

    private void write(Path file, JsonNode line, StandardOpenOption mode) {
        try {
            Files.createDirectories(directory);
            Files.writeString(file, MAPPER.writeValueAsString(line) + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, mode, StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new UncheckedIOException("无法写入会话文件 " + file, e);
        }
    }

    private Path file(String sessionId) {
        if (!sessionId.matches("[A-Za-z0-9-]+")) {
            throw new IllegalArgumentException("会话 id 只能包含字母、数字和短横线：" + sessionId);
        }
        return directory.resolve(sessionId + ".jsonl");
    }
}
```

逐段看：

**`ObjectMapper` 的配置。** `JavaTimeModule` 让 Jackson 认识 `java.time` 的类型；关闭两个 `*_AS_TIMESTAMPS`，时间写成 `2026-12-01T15:14:32Z`、时长写成 `PT0.02S`（ISO-8601 格式），而不是一串数字，人能读懂。

**`EVENT_TYPES`：从类名找到 record 类型。** `SessionEvent.class.getPermittedSubclasses()` 是 Java 17 为 sealed 类型提供的反射方法，返回所有允许的子类型。用它建立"类名 → 类型"的映射，**新增事件类型时这里不用改**。

**`create`**：用 `CREATE_NEW` 打开文件，文件已存在时失败，不会意外覆盖一个已有的会话。

**`append`**：手工拼出一行 JSON 对象：序号、时间、Agent、类型名、事件内容。`valueToTree` 把 record 转成 JSON 节点。

**`write`**：每次追加都是"打开 → 写一行 → 关闭"。看起来很浪费，但好处是**每条事件写完就真正到了操作系统**，进程随时崩溃都不会丢已经返回的事件；而且不需要管理一堆打开的文件句柄。桌面应用里每秒最多几次写入，这点开销可以忽略。

**`load`**：`Files.lines` 是惰性读取的流，`skip(1)` 跳过元信息行。每行交给 `parseEntry`，解析失败的返回 `Optional.empty()`，被跳过。

**`infos()`：懒加载的元信息。** 第一次访问时扫描目录，只读每个文件的第一行。读不了的文件跳过。

**`file()`：校验会话 id。** id 会被拼进文件路径，如果有人构造了 `../../etc/passwd` 这样的 id，就可能读写任意文件。会话 id 都是 UUID，只允许字母、数字和短横线，其他一律拒绝。**任何把外部输入拼进文件路径的地方都要这样校验。**

**所有公开方法都是 `synchronized` 的**：同一个文件不会被两个线程同时写。

### 3. `JsonlStorePlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/jsonlstore/JsonlStorePlugin.java
package com.pubbge.liharness.plugins.jsonlstore;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.session.SessionStore;

/** 把会话保存为插件数据目录下的 JSONL 文件，每个会话一个文件，重启后会话还在。 */
public final class JsonlStorePlugin implements Plugin {

    @Override
    public String id() {
        return "jsonl-store";
    }

    @Override
    public String description() {
        return "把会话保存到磁盘，重启后还在";
    }

    @Override
    public void apply(PluginContext context) {
        context.provide(SessionStore.class, new JsonlSessionStore(context.dataDirectory().resolve("sessions")));
    }
}
```

用 `context.dataDirectory()` 得到插件专属的目录，不用关心数据目录在哪。

### 4. `BuiltinPlugins`

把 `MemoryStorePlugin` 换成 `JsonlStorePlugin`：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
@@ -3,7 +3,7 @@
 import com.pubbge.liharness.kernel.Plugin;
 import com.pubbge.liharness.plugins.agentloop.AgentLoopPlugin;
 import com.pubbge.liharness.plugins.calculator.CalculatorPlugin;
-import com.pubbge.liharness.plugins.memorystore.MemoryStorePlugin;
+import com.pubbge.liharness.plugins.jsonlstore.JsonlStorePlugin;
 import com.pubbge.liharness.plugins.mock.MockPlugin;
 import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
 import com.pubbge.liharness.plugins.time.TimePlugin;
@@ -18,7 +18,7 @@
 
     public static List<Plugin> all() {
         return List.of(
-            new MemoryStorePlugin(),
+            new JsonlStorePlugin(),
             new MockPlugin(),
             new OpenAiPlugin(),
             new TimePlugin(),
```

`MemoryStorePlugin` 的代码保留：测试里用它，速度快、不留文件。

## 前端改动

无。

## 验证

```bash
./mvnw -q package -DskipTests
rm -rf ~/.liharness-dev
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev
```

在桌面应用或用 curl 聊几句，然后看看文件：

```bash
ls ~/.liharness-dev/plugins/jsonl-store/sessions/
cat ~/.liharness-dev/plugins/jsonl-store/sessions/<会话 id>.jsonl
```

每一行就是界面上的一个事件。重启后端，会话列表和内容都还在。

**模拟崩溃**：在文件末尾手工追加半行内容，比如 `{"sequence":99,"at":"bad`，重启后端，会话依然能打开，日志里有一条"跳过会话 … 中无法解析的一行"。

## 常见问题

**启动时报 `Java 8 date/time type java.time.Instant not supported by default`。** `ObjectMapper` 没有注册 `JavaTimeModule`，或者 pom 里缺少 `jackson-datatype-jsr310`。

**桌面应用的会话在哪？** 在应用数据目录下的 `plugins/jsonl-store/sessions/`，macOS 上是 `~/Library/Application Support/com.pubbge.liharness/plugins/jsonl-store/sessions/`。

## 思考题

上面的"模拟崩溃"实验里，坏掉的那半行**没有换行符**。如果之后继续在这个会话里提问，下一条事件会被追加到同一行，和半行内容粘在一起，于是这条新事件也读不出来了。

怎么修复？提示：可以在加载会话时检查文件是否以换行符结尾，不是的话先补一个换行符；或者在 `append` 前检查。参考答案没有处理这个情况，你可以自己改进它。

## 小结

会话现在保存在磁盘上，格式简单、可读、崩溃安全。更换存储只是更换一个插件。

到这里，Harness 的基础设施（模型、插件、配置、会话、工具）都齐了。接下来的章节都是在这个基础上加能力。→ [第 10 章](10-files-and-web.md)：让 Agent 能读写文件、抓取网页。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[08 工具与 Agent Loop](08-tools.md) · 下一章：[10 文件、网页工具与工作区](10-files-and-web.md)
<!-- nav:end -->
