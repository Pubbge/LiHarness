# 12 系统提示词、记忆与待办

## 本章目标

1. **系统提示词**：告诉模型"你是谁、在什么环境里、该怎么做事"。它不是一段写死的字符串，而是由多个插件各自贡献的**段落**拼起来的。
2. **记忆**（`memory` 工具）：用户说"记住：我的工位在 3 楼靠窗"，模型保存这条事实，之后每一轮都能看到。
3. **待办**（`todo` 工具）：多步任务开始时，模型先把步骤写成清单，做完一步勾一步，用户在右侧面板实时看到进度。

做完之后：说"记住我喜欢简洁的回答"，右侧"跨轮记忆"面板出现这条；之后每次提问模型都会遵守。让它"规划一个三天的北京行程"，右侧"待办"面板出现一条条步骤。

## 设计

### 系统提示词由段落组成

一个能用的系统提示词通常包含：身份和行为规则、当前时间和环境、当前 Agent 的角色说明、已记住的事实、可用技能的清单……这些内容来自不同的地方，有的固定不变，有的每轮都变，有的只在某些插件启用时才有。

如果写成一个大模板，每加一项能力都要改模板。我们的做法：系统提示词是扩展点 `PROMPT_SECTION` 上的一组**段落**，每个插件贡献自己的部分：

```java
public interface PromptSection extends Extension {
    int order();                                    // 越小越靠前
    Optional<String> render(PromptContext context); // 与当前上下文无关时返回 empty
}
```

内核的 `SystemPromptAssembler` 按 `order` 排序、逐个渲染、用空行拼接。**每次调用模型前都重新渲染**，所以段落可以包含时间、记忆等动态内容。

本章结束时的段落：

| order | 段落 | 插件 | 内容 |
|---|---|---|---|
| 0 | `identity` | `base-prompt` | 身份与行为规则 |
| 100 | `environment` | `base-prompt` | 当前时间（精确到分钟）、操作系统、工作区 |
| 150 | `memory` | `memory` | 已记住的事实 |

后面的章节还会加入：200 角色说明（[第 15 章](15-agents.md)）、300/310 技能（[第 13 章](13-skills.md)）。

**顺序的考虑：稳定的放前面，变化的放后面。** DeepSeek、OpenAI 等服务对请求的**前缀**有缓存：和上一次请求开头相同的部分，计费更便宜、处理更快。身份规则从不变化，放在最前面；时间每分钟变一次（所以只精确到分钟，而不是秒）；记忆随对话变化，放在后面。

**段落里不罗列工具。** 工具清单已经以 `tools` 字段随请求发送了，在提示词里再写一遍既浪费 token，又容易和实际可用的工具不一致。

### 记忆与待办：状态存在调用历史里

记忆和待办都是"属于这个会话的状态"。存在哪里？

最直接的想法是插件自己维护一个 `Map<会话 id, 记忆>`，再写到某个文件里。但这样要处理：持久化、重启后加载、清空对话时同步清空、删除会话时同步删除、子会话要不要继承……

更好的做法是：**不单独存储，从会话日志里重放出来。** 每一次成功的 `memory` 调用都已经记在日志里了（`AssistantMessage.toolCalls` 里有参数，`ToolCallFinished` 里有结果）。要知道当前记忆，就把这些调用按顺序"重放"一遍：`write` 就放入，`delete` 就删除。

好处是这些问题全都自动解决了：

- **持久化**：会话日志已经持久化了；
- **清空对话**：只重放最后一次 `HistoryCleared` 之后的调用，清空后记忆自然为空；
- **删除会话**：状态随会话一起消失；
- **审计**：记忆的每一次变化都在日志里，时序图上看得见。

内核在 `api` 里提供了一个工具类 `ToolCalls.succeeded(session, toolName)`，返回某个工具在最近一次清空之后所有**成功**的调用及其结果。失败的调用（参数错了）不会改变状态，所以不重放。

代价是每次读取都要遍历日志。一个会话几百条事件，遍历一次是微秒级的，完全不是问题。

### 记忆如何影响回答

记忆插件注册了一个提示词段落（order 150），把当前记忆列在系统提示词里。模型不需要每轮都调用 `memory read`，就能直接"记得"。

`memory` 工具本身支持 `write`、`read`、`keys`、`delete` 四个命令。

## 跟着写

### 1. `api/prompt`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/prompt/PromptSection.java
package com.pubbge.liharness.prompt;

import com.pubbge.liharness.kernel.Extension;
import java.util.Optional;

/** 系统提示词的一个段落。每次调用模型前都会重新渲染，所以可以包含时间、工作区状态等动态内容。 */
public interface PromptSection extends Extension {

    /** 越小越靠前。 */
    int order();

    /** 本段内容；与当前上下文无关时返回 empty。 */
    Optional<String> render(PromptContext context);
}
```

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/prompt/PromptContext.java
package com.pubbge.liharness.prompt;

import com.pubbge.liharness.session.Session;
import java.nio.file.Path;

/**
 * 组装系统提示词时可用的信息。
 *
 * @param agent        正在运行的 Agent 名
 * @param instructions 这个 Agent 角色定义里的说明，可能为空
 * @param session      当前会话，可以从中读取本回合的事件
 * @param input        本回合的用户输入
 */
public record PromptContext(String agent, String instructions, Path workspace, Session session, String input) {
}
```

`PromptContext` 把段落可能需要的信息都带上：哪个 Agent、它的角色说明、工作区、会话（可以读本回合的事件）、本回合的用户输入。

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/prompt/SystemPromptAssembler.java
package com.pubbge.liharness.prompt;

/** 按顺序渲染全部 {@link PromptSection} 并拼接成系统提示词。由内核提供。 */
public interface SystemPromptAssembler {

    String assemble(PromptContext context);
}
```

`ExtensionPoints` 加上 `PROMPT_SECTION`：

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
@@ -4,6 +4,7 @@
 import com.pubbge.liharness.guard.ContentGuard;
 import com.pubbge.liharness.llm.ModelProvider;
 import com.pubbge.liharness.observe.Inspector;
+import com.pubbge.liharness.prompt.PromptSection;
 import com.pubbge.liharness.tool.Tool;
 import com.pubbge.liharness.tool.ToolInterceptor;
 
@@ -21,6 +22,10 @@
     public static final ExtensionPoint<ToolInterceptor> TOOL_INTERCEPTOR =
         ExtensionPoint.of("tool-interceptor", ToolInterceptor.class);
 
+    /** 系统提示词段落，按 {@link PromptSection#order()} 从小到大拼接。 */
+    public static final ExtensionPoint<PromptSection> PROMPT_SECTION =
+        ExtensionPoint.of("prompt-section", PromptSection.class);
+
     /** 输入与输出的确定性检查。 */
     public static final ExtensionPoint<ContentGuard> CONTENT_GUARD =
         ExtensionPoint.of("content-guard", ContentGuard.class);
```

### 2. `api/session/ToolCalls`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/session/ToolCalls.java
package com.pubbge.liharness.session;

import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.tool.ToolResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 从会话日志中查询工具调用。把状态保存在调用历史里的工具（例如记忆、待办）用它重放出当前状态，
 * 这样状态随会话一起持久化，清空对话时也一起清空。
 */
public final class ToolCalls {

    private ToolCalls() {
    }

    /** 一次已完成的工具调用。 */
    public record Recorded(ToolCall call, ToolResult result) {
    }

    /** 最后一次清空对话之后，某个工具执行成功的调用，按发生顺序排列。 */
    public static List<Recorded> succeeded(Session session, String toolName) {
        List<SessionEntry> entries = session.entries();
        int start = 0;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).event() instanceof SessionEvent.HistoryCleared) {
                start = i + 1;
                break;
            }
        }
        Map<String, ToolCall> calls = new HashMap<>();
        List<Recorded> recorded = new ArrayList<>();
        for (SessionEntry entry : entries.subList(start, entries.size())) {
            if (entry.event() instanceof SessionEvent.AssistantMessage message) {
                message.toolCalls().stream().filter(c -> c.name().equals(toolName)).forEach(c -> calls.put(c.id(), c));
            } else if (entry.event() instanceof SessionEvent.ToolCallFinished finished
                    && !finished.result().error() && calls.containsKey(finished.callId())) {
                recorded.add(new Recorded(calls.remove(finished.callId()), finished.result()));
            }
        }
        return recorded;
    }
}
```

- 先从后往前找最后一次 `HistoryCleared`。
- 正向遍历：遇到助手消息，记下其中这个工具的调用（按 id）；遇到成功的 `ToolCallFinished`，且 id 对得上，就产生一条记录。
- 这和[第 08 章](08-tools.md) `MessageProjection` 的配对逻辑是同一个思路。

它放在 `api` 里而不是某个插件里：任何"把状态存在调用历史里"的插件都可以用。

### 3. `runtime`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/prompt/OrderedSystemPromptAssembler.java
package com.pubbge.liharness.runtime.prompt;

import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import com.pubbge.liharness.prompt.SystemPromptAssembler;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** 按 {@link PromptSection#order()} 渲染并以空行拼接。单个段落渲染失败时跳过该段并记录日志。 */
public final class OrderedSystemPromptAssembler implements SystemPromptAssembler {

    private static final System.Logger LOG = System.getLogger(OrderedSystemPromptAssembler.class.getName());

    private final Extensions<PromptSection> sections;

    public OrderedSystemPromptAssembler(Extensions<PromptSection> sections) {
        this.sections = sections;
    }

    @Override
    public String assemble(PromptContext context) {
        List<String> parts = new ArrayList<>();
        for (PromptSection section : sections.all().stream().sorted(Comparator.comparingInt(PromptSection::order)).toList()) {
            try {
                Optional<String> text = section.render(context);
                text.filter(t -> !t.isBlank()).ifPresent(t -> parts.add(t.strip()));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "提示词段落 " + section.name() + " 渲染失败，已跳过", e);
            }
        }
        return String.join("\n\n", parts);
    }
}
```

**单个段落渲染失败时跳过它**，而不是让整个回合失败：某个插件的段落有 bug，不应该让用户完全无法对话。空白的段落也跳过。

`Harness` 注册这个服务：

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
@@ -8,6 +8,7 @@
 import com.pubbge.liharness.kernel.Extensions;
 import com.pubbge.liharness.kernel.Plugin;
 import com.pubbge.liharness.llm.ModelCatalog;
+import com.pubbge.liharness.prompt.SystemPromptAssembler;
 import com.pubbge.liharness.runtime.agent.TurnRunner;
 import com.pubbge.liharness.runtime.config.CredentialsFile;
 import com.pubbge.liharness.runtime.config.SettingsFile;
@@ -16,6 +17,7 @@
 import com.pubbge.liharness.runtime.kernel.PluginHost;
 import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
 import com.pubbge.liharness.runtime.llm.ProviderModelCatalog;
+import com.pubbge.liharness.runtime.prompt.OrderedSystemPromptAssembler;
 import com.pubbge.liharness.runtime.session.EventSourcedSessions;
 import com.pubbge.liharness.runtime.tool.ToolPipeline;
 import com.pubbge.liharness.session.Sessions;
@@ -34,8 +36,8 @@
 /**
  * 一个运行中的 LiHarness 实例：内核、内核服务和已安装的插件。
  *
- * <p>启动时先把内核服务（{@link Credentials}、{@link Sessions}、{@link ToolInvoker}、{@link ModelCatalog}）
- * 注册到服务表，再按顺序安装插件。外层（如 HTTP 服务）只通过这个类访问内核。
+ * <p>启动时先把内核服务（{@link Credentials}、{@link Sessions}、{@link ToolInvoker}、{@link ModelCatalog}、
+ * {@link SystemPromptAssembler}）注册到服务表，再按顺序安装插件。外层（如 HTTP 服务）只通过这个类访问内核。
  */
 public final class Harness implements AutoCloseable {
 
@@ -70,6 +72,8 @@
         services.provide(ModelCatalog.class, models);
         services.provide(ToolInvoker.class, new ToolPipeline(extensions.extensions(ExtensionPoints.TOOL),
             extensions.extensions(ExtensionPoints.TOOL_INTERCEPTOR)));
+        services.provide(SystemPromptAssembler.class,
+            new OrderedSystemPromptAssembler(extensions.extensions(ExtensionPoints.PROMPT_SECTION)));
         builder.plugins.forEach(plugins::install);
     }
 
```

### 4. `plugins/prompt`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/prompt/IdentitySection.java
package com.pubbge.liharness.plugins.prompt;

import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import java.util.Optional;

/** 助手的身份和行为规则。只写行为边界，不罗列工具：工具清单随请求单独发给模型。 */
final class IdentitySection implements PromptSection {

    private static final String RULES = """
        你是 LiHarness，一个运行在用户电脑上的 AI 助手。
        规则：
        1. 闲聊直接回答；需要实时数据、计算、时间、文件、命令、持久记忆或任务清单时，调用对应的工具，不要编造结果。
        2. 多步任务先用 todo 工具拆解计划，边做边勾掉。
        3. 用户说出值得记住的稳定事实时，用 memory 工具保存。
        4. 工具的结果只用来支撑回答，不要向用户复述原始输出。
        5. 回答使用用户的语言，简洁明了。""";

    @Override
    public String name() {
        return "identity";
    }

    @Override
    public int order() {
        return 0;
    }

    @Override
    public Optional<String> render(PromptContext context) {
        return Optional.of(RULES);
    }
}
```

规则只写**行为边界**：什么时候该用工具、不要编造结果、多步任务先拆计划、值得记住的事实要保存、用用户的语言回答。

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/prompt/EnvironmentSection.java
package com.pubbge.liharness.plugins.prompt;

import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Optional;

/** 当前日期、操作系统和工作区路径。精确到分钟，避免每秒都改变提示词前缀而影响缓存。 */
final class EnvironmentSection implements PromptSection {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final Clock clock;

    EnvironmentSection(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String name() {
        return "environment";
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public Optional<String> render(PromptContext context) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        return Optional.of("运行环境：\n- 当前时间：" + now.format(FORMAT) + " "
            + now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.CHINA) + "（" + now.getZone().getId() + "）\n"
            + "- 操作系统：" + System.getProperty("os.name") + "\n"
            + "- 工作区：" + context.workspace().toAbsolutePath());
    }
}
```

模型本身不知道今天几号，没有这一段，它会按训练数据的时间回答"今天"。

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/prompt/BasePromptPlugin.java
package com.pubbge.liharness.plugins.prompt;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.time.Clock;

/** 登记系统提示词的基础段落：身份与规则、运行环境。 */
public final class BasePromptPlugin implements Plugin {

    @Override
    public String id() {
        return "base-prompt";
    }

    @Override
    public String description() {
        return "系统提示词的基础段落";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.PROMPT_SECTION, new IdentitySection());
        context.register(ExtensionPoints.PROMPT_SECTION, new EnvironmentSection(Clock.systemDefaultZone()));
    }
}
```

### 5. `plugins/memory`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/memory/MemoryState.java
package com.pubbge.liharness.plugins.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.ToolCalls;
import java.util.LinkedHashMap;
import java.util.Map;

/** 重放会话中成功的 memory 调用，得到当前记忆。 */
final class MemoryState {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MemoryState() {
    }

    static Map<String, String> of(Session session) {
        Map<String, String> facts = new LinkedHashMap<>();
        for (ToolCalls.Recorded recorded : ToolCalls.succeeded(session, MemoryTool.NAME)) {
            JsonNode args;
            try {
                args = MAPPER.readTree(recorded.call().arguments());
            } catch (Exception e) {
                continue;
            }
            String key = args.path("key").asText("");
            switch (args.path("command").asText("")) {
                case "write" -> facts.put(key, args.path("value").asText(""));
                case "delete" -> facts.remove(key);
                default -> {
                }
            }
        }
        return facts;
    }
}
```

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/memory/MemoryTool.java
package com.pubbge.liharness.plugins.memory;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.util.Map;

/** 读写会话的跨轮记忆。写入和删除的效果由调用历史保存，见 {@link MemoryState}。 */
final class MemoryTool implements Tool {

    static final String NAME = "memory";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "跨轮记忆。用户说出值得记住的稳定事实时用 write 保存；command：write 保存、read 读取、keys 列出、delete 删除。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "command":{"type":"string","enum":["write","read","keys","delete"],"description":"记忆操作"},
              "key":{"type":"string","description":"记忆的键"},
              "value":{"type":"string","description":"write 时要保存的值"}},
             "required":["command"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        Map<String, String> facts = MemoryState.of(context.session());
        String command = arguments.string("command");
        String key = arguments.optionalString("key").orElse("").strip();
        return switch (command) {
            case "write" -> {
                String value = arguments.optionalString("value").orElse("").strip();
                if (key.isEmpty() || value.isEmpty()) {
                    yield ToolResult.error("write 需要非空的 key 和 value");
                }
                yield ToolResult.ok("已保存 " + key + "（当前记忆 " + (facts.containsKey(key) ? facts.size() : facts.size() + 1) + " 项）");
            }
            case "read" -> facts.containsKey(key) ? ToolResult.ok(key + " = " + facts.get(key))
                : ToolResult.ok(key + " 不存在。当前记忆的键：" + facts.keySet());
            case "keys" -> ToolResult.ok(facts.isEmpty() ? "记忆为空" : "记忆：" + facts);
            case "delete" -> facts.containsKey(key) ? ToolResult.ok("已删除 " + key) : ToolResult.error(key + " 不存在");
            default -> ToolResult.error("未知的 command：" + command + "，可用 write、read、keys、delete");
        };
    }
}
```

工具执行时先重放出当前状态，再做操作，返回给模型的结果里带上当前记忆的数量。**工具本身不保存任何东西**：它的"写入"就是这次调用本身，成功之后就记在日志里了。

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/memory/MemoryPlugin.java
package com.pubbge.liharness.plugins.memory;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import com.pubbge.liharness.session.Sessions;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 跨轮记忆：模型用 memory 工具保存值得记住的事实，之后每一轮都会把它们放进系统提示词。
 *
 * <p>记忆属于会话，由会话里 memory 工具的调用历史重放得到，清空对话时一起清空。
 */
public final class MemoryPlugin implements Plugin {

    @Override
    public String id() {
        return "memory";
    }

    @Override
    public String description() {
        return "在一个会话中跨轮记住关键事实";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Sessions.class);
    }

    @Override
    public void apply(PluginContext context) {
        Sessions sessions = context.service(Sessions.class);
        context.register(ExtensionPoints.TOOL, new MemoryTool());
        context.register(ExtensionPoints.PROMPT_SECTION, new RememberedFacts());
        context.register(ExtensionPoints.INSPECTOR, new MemoryInspector(sessions));
    }

    /** 把已记住的事实放进系统提示词，模型不必每轮都调用工具读取。 */
    private static final class RememberedFacts implements PromptSection {

        @Override
        public String name() {
            return "memory";
        }

        @Override
        public int order() {
            return 150;
        }

        @Override
        public Optional<String> render(PromptContext context) {
            Map<String, String> facts = MemoryState.of(context.session());
            if (facts.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of("已记住的事实（来自 memory 工具）：\n" + facts.entrySet().stream()
                .map(e -> "- " + e.getKey() + "：" + e.getValue()).collect(Collectors.joining("\n")));
        }
    }

    /** 面板中的"跨轮记忆"：键值对。 */
    private record MemoryInspector(Sessions sessions) implements Inspector {

        @Override
        public String name() {
            return "memory";
        }

        @Override
        public Object inspect(String sessionId) {
            return sessionId == null ? Map.of() : sessions.find(sessionId).map(MemoryState::of).orElse(Map.of());
        }
    }
}
```

一个插件注册了三样东西：工具、提示词段落、观测面板。它们都从同一份日志读取状态。

### 6. `plugins/todo`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/todo/TodoList.java
package com.pubbge.liharness.plugins.todo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.ToolCalls;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/** 会话的待办清单，由成功的 todo 调用重放得到。 */
final class TodoList {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 一条待办。 */
    record Item(String text, boolean done) {
    }

    private final List<Item> items = new ArrayList<>();

    static TodoList of(Session session) {
        TodoList list = new TodoList();
        for (ToolCalls.Recorded recorded : ToolCalls.succeeded(session, TodoTool.NAME)) {
            try {
                JsonNode args = MAPPER.readTree(recorded.call().arguments());
                String item = args.path("item").asText("").strip();
                switch (args.path("action").asText("")) {
                    case "add" -> list.add(item);
                    case "complete" -> list.complete(item);
                    default -> {
                    }
                }
            } catch (Exception e) {
                // 参数无法解析的调用当时就失败了，不会出现在成功记录里；这里只是防御
            }
        }
        return list;
    }

    List<Item> items() {
        return List.copyOf(items);
    }

    void add(String text) {
        items.add(new Item(text, false));
    }

    /** 按序号（从 1 开始）或文字找到第一条未完成的待办并勾掉，返回它的位置。 */
    OptionalInt complete(String indexOrText) {
        OptionalInt index = find(indexOrText);
        index.ifPresent(i -> items.set(i, new Item(items.get(i).text(), true)));
        return index;
    }

    OptionalInt find(String indexOrText) {
        try {
            int index = Integer.parseInt(indexOrText.strip()) - 1;
            if (index >= 0 && index < items.size()) {
                return OptionalInt.of(index);
            }
        } catch (NumberFormatException e) {
            // 不是序号，按文字匹配
        }
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).done() && items.get(i).text().contains(indexOrText.strip())) {
                return OptionalInt.of(i);
            }
        }
        return OptionalInt.empty();
    }

    String render() {
        if (items.isEmpty()) {
            return "当前没有待办";
        }
        StringBuilder out = new StringBuilder("当前计划：\n");
        for (int i = 0; i < items.size(); i++) {
            out.append(i + 1).append(". [").append(items.get(i).done() ? "x" : " ").append("] ").append(items.get(i).text()).append('\n');
        }
        return out.toString().strip();
    }
}
```

`complete` 可以用序号（"1"）也可以用文字（"订酒店"）找待办：模型两种都会用。

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/todo/TodoTool.java
package com.pubbge.liharness.plugins.todo;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.util.OptionalInt;

/** 维护当前任务的计划清单。 */
final class TodoTool implements Tool {

    static final String NAME = "todo";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "维护当前任务的计划清单。多步任务开始时用 action=add 逐条拆解步骤，每完成一步用 action=complete 勾掉；"
            + "清单对用户实时可见。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "action":{"type":"string","enum":["add","complete","list"],"description":"add 添加、complete 完成、list 查看"},
              "item":{"type":"string","description":"add 时为待办内容；complete 时为序号或关键词"}},
             "required":["action"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        TodoList list = TodoList.of(context.session());
        String item = arguments.optionalString("item").orElse("").strip();
        return switch (arguments.string("action")) {
            case "add" -> {
                if (item.isEmpty()) {
                    yield ToolResult.error("add 需要非空的 item");
                }
                list.add(item);
                yield ToolResult.ok("已添加待办 " + list.items().size() + "：" + item);
            }
            case "complete" -> {
                OptionalInt index = list.complete(item);
                yield index.isPresent() ? ToolResult.ok("已完成：" + list.items().get(index.getAsInt()).text())
                    : ToolResult.error("没有找到待办：" + item + "\n" + list.render());
            }
            case "list" -> ToolResult.ok(list.render());
            default -> ToolResult.error("未知的 action，可用 add、complete、list");
        };
    }
}
```

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/todo/TodoPlugin.java
package com.pubbge.liharness.plugins.todo;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.session.Sessions;
import java.util.List;
import java.util.Set;

/**
 * 模型自己的计划：多步任务开始时用 todo 工具拆解步骤，每完成一步勾掉，界面实时显示。
 * 待办属于会话，由 todo 工具的调用历史重放得到。
 */
public final class TodoPlugin implements Plugin {

    @Override
    public String id() {
        return "todo";
    }

    @Override
    public String description() {
        return "让模型维护自己的任务清单";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Sessions.class);
    }

    @Override
    public void apply(PluginContext context) {
        Sessions sessions = context.service(Sessions.class);
        context.register(ExtensionPoints.TOOL, new TodoTool());
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "todo";
            }

            @Override
            public Object inspect(String sessionId) {
                return sessionId == null ? List.of() : sessions.find(sessionId).map(TodoList::of).map(TodoList::items).orElse(List.of());
            }
        });
    }
}
```

### 7. `plugins/agentloop`

`AgentLoop` 每一步都组装系统提示词：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoop.java
@@ -13,6 +13,8 @@
 import com.pubbge.liharness.llm.ModelCatalog;
 import com.pubbge.liharness.llm.ResolvedModel;
 import com.pubbge.liharness.llm.Tokens;
+import com.pubbge.liharness.prompt.PromptContext;
+import com.pubbge.liharness.prompt.SystemPromptAssembler;
 import com.pubbge.liharness.llm.ToolCall;
 import com.pubbge.liharness.llm.ToolSpec;
 import com.pubbge.liharness.session.ContextUsage;
@@ -43,12 +45,15 @@
     private final int maxSteps;
     private final ModelCatalog models;
     private final ToolInvoker tools;
+    private final SystemPromptAssembler prompts;
     private final Extensions<ContentGuard> guards;
 
-    AgentLoop(int maxSteps, ModelCatalog models, ToolInvoker tools, Extensions<ContentGuard> guards) {
+    AgentLoop(int maxSteps, ModelCatalog models, ToolInvoker tools, SystemPromptAssembler prompts,
+            Extensions<ContentGuard> guards) {
         this.maxSteps = maxSteps;
         this.models = models;
         this.tools = tools;
+        this.prompts = prompts;
         this.guards = guards;
     }
 
@@ -68,7 +73,7 @@
         ResolvedModel model = models.resolve(models.defaultModel());
         for (int step = 1; step <= maxSteps; step++) {
             run.cancel().throwIfCancelled();
-            String system = "";
+            String system = prompts.assemble(new PromptContext(name(), "", run.workspace(), session, run.input()));
             List<ToolSpec> specs = tools.specs(ToolFilter.ALL);
             List<Message> messages = session.messages();
             ChatRequest request = new ChatRequest(system, messages, specs, model.info().maxOutputTokens());
```

角色说明（`PromptContext` 的第二个参数）暂时传空字符串，[第 15 章](15-agents.md)有了角色文件后再填。

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopPlugin.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/agentloop/AgentLoopPlugin.java
@@ -4,6 +4,7 @@
 import com.pubbge.liharness.kernel.Plugin;
 import com.pubbge.liharness.kernel.PluginContext;
 import com.pubbge.liharness.llm.ModelCatalog;
+import com.pubbge.liharness.prompt.SystemPromptAssembler;
 import com.pubbge.liharness.tool.ToolInvoker;
 import java.util.Set;
 
@@ -22,13 +23,14 @@
 
     @Override
     public Set<Class<?>> requires() {
-        return Set.of(ModelCatalog.class, ToolInvoker.class);
+        return Set.of(ModelCatalog.class, ToolInvoker.class, SystemPromptAssembler.class);
     }
 
     @Override
     public void apply(PluginContext context) {
         AgentLoopSettings settings = context.config().bind(AgentLoopSettings.class);
         context.register(ExtensionPoints.AGENT, new AgentLoop(settings.maxSteps(), context.service(ModelCatalog.class),
-            context.service(ToolInvoker.class), context.extensions(ExtensionPoints.CONTENT_GUARD)));
+            context.service(ToolInvoker.class), context.service(SystemPromptAssembler.class),
+            context.extensions(ExtensionPoints.CONTENT_GUARD)));
     }
 }
```

#### `BuiltinPlugins`

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
@@ -6,10 +6,13 @@
 import com.pubbge.liharness.plugins.filesystem.FilesystemPlugin;
 import com.pubbge.liharness.plugins.guardrails.GuardrailsPlugin;
 import com.pubbge.liharness.plugins.jsonlstore.JsonlStorePlugin;
+import com.pubbge.liharness.plugins.memory.MemoryPlugin;
 import com.pubbge.liharness.plugins.mock.MockPlugin;
 import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
+import com.pubbge.liharness.plugins.prompt.BasePromptPlugin;
 import com.pubbge.liharness.plugins.shell.ShellPlugin;
 import com.pubbge.liharness.plugins.time.TimePlugin;
+import com.pubbge.liharness.plugins.todo.TodoPlugin;
 import com.pubbge.liharness.plugins.weather.WeatherPlugin;
 import com.pubbge.liharness.plugins.web.WebPlugin;
 import java.util.List;
@@ -32,6 +35,9 @@
             new FilesystemPlugin(),
             new ShellPlugin(),
             new WebPlugin(),
+            new MemoryPlugin(),
+            new TodoPlugin(),
+            new BasePromptPlugin(),
             new AgentLoopPlugin());
     }
 }
```

## 前端改动

无。"跨轮记忆"和"待办"面板已经在前端里了。

## 验证

### Mock 模型

| 输入 | 预期 |
|---|---|
| 记住：我的工位在 3 楼靠窗 | 调用 `memory write`；右侧"跨轮记忆"出现这一条 |
| 你还记得我刚才说的吗 | 调用 `memory keys` |
| 帮我规划一次三天的北京行程，拆成待办清单 | 调用 `todo add`；右侧"待办"出现一条 |
| 点顶栏的清空按钮 | 记忆和待办都清空了 |

### 真实模型

1. 说"记住：我叫小明，喜欢简洁的回答"，然后新开一轮问"我叫什么？"。模型直接回答，不需要再调用工具（记忆在系统提示词里）。
2. 让它"帮我在工作区里新建一个 Java 项目的目录结构，包含 src/main/java 和 pom.xml"，观察它先用 `todo` 拆出步骤，再一步步调用文件工具并勾掉待办。
3. 时序图里点开一次模型调用，"上下文构成"里能看到系统提示词占了多少 token。

想看完整的系统提示词，可以添加一个本地的假服务，或者临时在 `OpenAiRequests.body` 里打印请求体。

## 常见问题

**清空对话后记忆还在。** 检查 `ToolCalls.succeeded` 是否从最后一次 `HistoryCleared` 之后开始。

**记忆面板有内容，但模型不知道。** 检查 `MemoryPlugin` 是否注册了提示词段落、`AgentLoop` 是否在每一步调用了 `prompts.assemble`。

## 小结

系统提示词由插件贡献的段落组成，每次调用前重新渲染；记忆和待办的状态不单独存储，而是从会话日志里的工具调用重放出来。

下一章用同样的段落机制实现**技能**：把一份份操作说明书按需注入系统提示词。→ [第 13 章](13-skills.md)。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[11 护栏与人工审批](11-guardrails.md) · 下一章：[13 技能](13-skills.md)
<!-- nav:end -->
