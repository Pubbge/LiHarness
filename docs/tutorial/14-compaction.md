# 14 上下文压缩

## 本章目标

模型是无状态的，每次调用都要带上完整的历史。对话越长，每次调用的输入越多：越贵、越慢，最终会超过模型的上下文窗口直接报错。这一章在对话变长时自动**压缩**：把较早的内容交给模型写成一段摘要，之后的调用用摘要代替原文。

做完之后：在一个会话里连续聊十几轮，某个回合结束后，对话中间出现一条横幅"🗜 上下文已压缩：N 条消息中较早的 M 条写成了摘要，保留最近 K 条"，点开能看到摘要内容。之后的提问，右侧上下文构成里的消息数明显变少，但模型仍然记得之前聊过什么。

## 设计

### 压缩也是一个事件

按照事件溯源的思路，压缩**不修改**任何已有的事件，而是追加一条：

```
Compacted(summary, keepFromSequence, mode, messagesBefore, compacted, kept)
```

含义是"序号小于 `keepFromSequence` 的内容，由 `summary` 代替"。投影时：

```mermaid
flowchart LR
    subgraph 日志
        E1["1~20：较早的对话"]
        E2["21~30：最近的对话"]
        C["31：Compacted<br/>keepFrom=21"]
    end
    subgraph 投影出的消息
        S["[对话摘要] ……"]
        R["21~30 原样"]
    end
    E1 -. "被摘要代替" .-> S
    E2 --> R
```

好处：

- **原文永远都在。** 界面上照样能看到完整的历史（压缩横幅插在中间），只是发给模型的变短了。
- **可以重复压缩。** 再次压缩时，把上一次的摘要也作为输入，生成新的摘要。投影只看最后一次压缩。
- **清空对话后不受影响。** 投影先找最后一次 `HistoryCleared`，之前的压缩记录自然失效。

### 什么时候压缩

在**回合结束之后、在后台**检查：

- 只检查顶层会话（[第 15 章](15-agents.md)的子会话生命周期很短，没必要压缩）；
- 投影出的消息数超过阈值（默认 16 条）才压缩；
- 在插件自己的单线程里执行，不阻塞回合，也不阻塞事件发布。

为什么按消息数而不是 token 数？token 数更准确，但需要知道每个模型的上下文窗口、需要更准的分词。消息数是一个简单、可预测的近似，对演示和日常使用足够了。阈值和保留条数可以在 `settings.yaml` 的 `plugins.compaction` 里调整。

### 保留哪些

从后往前数，数够 `keepRecent`（默认 6）条消息之后，**遇到的第一条用户消息**作为保留部分的起点。为什么要从用户消息开始？如果从中间切开，可能把一次工具调用和它的结果分到两边：摘要里有调用、原文里有结果，投影出的消息就不合法了（[第 08 章](08-tools.md)的配对约束）。从用户消息开始，保证保留部分是完整的回合。

### 摘要怎么生成

把要压缩的部分整理成一份简短的文字记录（每条消息截取前 300 字），交给当前模型，用专门的提示词要求它保留目标、决定、事实、已完成的步骤和当前状态，丢弃寒暄和可以重新获取的细节。输出上限 1024 token。

**摘要失败时退化为滑动窗口**：模型调用失败（网络、限流），就直接丢弃较早的内容，摘要写成"（较早的对话已丢弃）"，`mode` 记为 `sliding`。总比因为上下文超长而完全无法对话要好。

### 并发

压缩在后台线程里追加事件，这时用户可能已经开始了下一个回合。`Session.append` 是同步的，两个线程追加的事件按顺序进入日志；`keepFromSequence` 是确定的序号，无论压缩记录被追加在哪里，投影的结果都正确：保留部分之后新增的事件都在保留范围内。

## 跟着写

### 1. `SessionEvent`

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
@@ -68,6 +68,18 @@
     record TurnFinished(String turnId, TurnOutcome outcome, String error, TokenUsage usage) implements SessionEvent {
     }
 
+    /**
+     * 历史被压缩：序号小于 keepFromSequence 的内容由 summary 代替，之后的原样保留。
+     *
+     * @param mode           {@code summary} 由模型生成摘要；{@code sliding} 摘要失败，直接丢弃旧内容
+     * @param messagesBefore 压缩前的消息数
+     * @param compacted      被压缩的消息数
+     * @param kept           原样保留的消息数
+     */
+    record Compacted(String summary, long keepFromSequence, String mode, int messagesBefore, int compacted, int kept)
+            implements SessionEvent {
+    }
+
     /** 用户清空了对话。之前的内容不再发给模型，也不再显示。 */
     record HistoryCleared() implements SessionEvent {
     }
```

`mode` 用字符串而不是枚举：它只用于显示，以后增加新的压缩方式时，旧版本读到不认识的值也不会出错。

### 2. `MessageProjection`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/session/MessageProjection.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/session/MessageProjection.java
@@ -14,12 +14,14 @@
  *
  * <ul>
  *   <li>最后一次 {@link SessionEvent.HistoryCleared} 之前的内容全部忽略；</li>
+ *   <li>最后一次 {@link SessionEvent.Compacted} 之后，被压缩的部分由一条摘要消息代替；</li>
  *   <li>助手消息中的每个工具调用后面都有对应的工具消息：没有结果的调用（回合中途结束）补一条"未执行"的错误结果；
  *       找不到对应调用的结果被丢弃。</li>
  * </ul>
  */
 final class MessageProjection {
 
+    static final String SUMMARY_PREFIX = "[对话摘要]\n";
     static final String NOT_EXECUTED = "未执行：回合在执行这个工具之前结束了";
 
     private MessageProjection() {
@@ -33,10 +35,25 @@
                 break;
             }
         }
+        SessionEvent.Compacted compacted = null;
+        for (int i = entries.size() - 1; i >= start; i--) {
+            if (entries.get(i).event() instanceof SessionEvent.Compacted c) {
+                compacted = c;
+                break;
+            }
+        }
+
         List<Message> messages = new ArrayList<>();
+        if (compacted != null) {
+            messages.add(Message.user(SUMMARY_PREFIX + compacted.summary()));
+        }
         Map<String, Boolean> pending = new LinkedHashMap<>();
         for (int i = start; i < entries.size(); i++) {
-            SessionEvent event = entries.get(i).event();
+            SessionEntry entry = entries.get(i);
+            if (compacted != null && entry.sequence() < compacted.keepFromSequence()) {
+                continue;
+            }
+            SessionEvent event = entry.event();
             if (event instanceof SessionEvent.UserMessage user) {
                 closePending(messages, pending);
                 messages.add(Message.user(user.text()));
```

- 在最后一次清空之后，找最后一次压缩；
- 有压缩时，第一条消息是带前缀 `[对话摘要]` 的用户消息；
- 遍历时跳过序号小于 `keepFromSequence` 的事件。

摘要作为一条**用户消息**放进去，而不是放进系统提示词：它是对话内容的一部分，放在消息里位置最自然；而且系统提示词每次都重新组装，放在那里会让前缀缓存失效。

### 3. `plugins/compaction`

#### `CompactionSettings`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/compaction/CompactionSettings.java
package com.pubbge.liharness.plugins.compaction;

/**
 * compaction 插件的配置。
 *
 * @param threshold  会话的模型消息超过这个数时触发压缩
 * @param keepRecent 压缩时原样保留的最近消息数（至少）
 */
public record CompactionSettings(Integer threshold, Integer keepRecent) {

    static final int THRESHOLD = 16;
    static final int KEEP_RECENT = 6;

    public CompactionSettings {
        threshold = threshold == null || threshold <= 0 ? THRESHOLD : threshold;
        keepRecent = keepRecent == null || keepRecent <= 0 ? KEEP_RECENT : keepRecent;
    }
}
```

#### `Compactor`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/compaction/Compactor.java
package com.pubbge.liharness.plugins.compaction;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import java.lang.System.Logger.Level;
import java.util.List;
import java.util.OptionalLong;

/**
 * 会话的模型消息超过阈值时，把较早的部分交给模型写成摘要，记一条 {@link SessionEvent.Compacted}；
 * 投影时被压缩的部分由摘要代替。摘要失败时退化为直接丢弃较早的部分（滑动窗口）。
 *
 * <p>保留部分总是从某条用户消息开始，不会把一次工具调用和它的结果拆开。
 */
final class Compactor {

    static final String PROMPT = """
        压缩下面这段 Agent 会话。保留：目标、做出的决定、稳定的事实、已完成的步骤、当前状态和下一步。
        丢弃寒暄和可以重新获取的细节。不确定的信息标为"未验证"。直接输出简洁的摘要。""";
    private static final System.Logger LOG = System.getLogger(Compactor.class.getName());
    private static final int SUMMARY_TOKENS = 1024;
    private static final int SNIPPET = 300;

    private final ModelCatalog models;
    private final CompactionSettings settings;

    Compactor(ModelCatalog models, CompactionSettings settings) {
        this.models = models;
        this.settings = settings;
    }

    /** 需要时压缩。返回是否写入了压缩记录。 */
    boolean compactIfNeeded(Session session) {
        int before = session.messages().size();
        if (before <= settings.threshold()) {
            return false;
        }
        List<SessionEntry> entries = session.entries();
        int start = startOfLiveHistory(entries);
        OptionalLong boundary = boundary(entries, start);
        if (boundary.isEmpty()) {
            return false;
        }
        long keepFrom = boundary.getAsLong();
        String transcript = transcript(entries, start, keepFrom);
        int kept = countMessages(entries, keepFrom);
        String summary;
        String mode;
        try {
            summary = summarize(transcript);
            mode = "summary";
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "会话 " + session.info().id() + " 的摘要生成失败，改用滑动窗口：" + e.getMessage());
            summary = "（较早的对话已丢弃）";
            mode = "sliding";
        }
        session.append(new SessionEvent.Compacted(summary, keepFrom, mode, before, Math.max(0, before - kept), kept), null);
        return true;
    }

    /** 最后一次清空对话或上一次压缩保留部分的起点之后，才是需要考虑的历史。 */
    private static int startOfLiveHistory(List<SessionEntry> entries) {
        for (int i = entries.size() - 1; i >= 0; i--) {
            SessionEvent event = entries.get(i).event();
            if (event instanceof SessionEvent.HistoryCleared) {
                return i + 1;
            }
            if (event instanceof SessionEvent.Compacted c) {
                for (int j = 0; j < entries.size(); j++) {
                    if (entries.get(j).sequence() >= c.keepFromSequence()) {
                        return j;
                    }
                }
            }
        }
        return 0;
    }

    /** 从后往前数消息，数够 keepRecent 后遇到的第一条用户消息作为保留部分的起点。 */
    private OptionalLong boundary(List<SessionEntry> entries, int start) {
        int counted = 0;
        for (int i = entries.size() - 1; i > start; i--) {
            SessionEvent event = entries.get(i).event();
            counted += isMessage(event) ? 1 : 0;
            if (counted >= settings.keepRecent() && event instanceof SessionEvent.UserMessage) {
                return OptionalLong.of(entries.get(i).sequence());
            }
        }
        return OptionalLong.empty();
    }

    private String summarize(String transcript) {
        ResolvedModel model = models.resolve(models.defaultModel());
        ChatRequest request = new ChatRequest(PROMPT, List.of(Message.user(transcript)), List.of(),
            Math.min(SUMMARY_TOKENS, model.info().maxOutputTokens()));
        String summary = model.model().stream(request, CancellationToken.NONE).collect(chunk -> { }).text().strip();
        if (summary.isEmpty()) {
            throw new IllegalStateException("模型返回了空摘要");
        }
        return summary;
    }

    private static String transcript(List<SessionEntry> entries, int start, long keepFrom) {
        StringBuilder out = new StringBuilder();
        for (SessionEntry entry : entries.subList(start, entries.size())) {
            if (entry.sequence() >= keepFrom) {
                break;
            }
            SessionEvent event = entry.event();
            if (event instanceof SessionEvent.Compacted c) {
                out.append("此前的摘要：").append(c.summary()).append('\n');
            } else if (event instanceof SessionEvent.UserMessage m) {
                out.append("用户：").append(snippet(m.text())).append('\n');
            } else if (event instanceof SessionEvent.AssistantMessage m && !m.text().isEmpty()) {
                out.append("助手：").append(snippet(m.text())).append('\n');
            } else if (event instanceof SessionEvent.ToolCallFinished m) {
                out.append("工具 ").append(m.toolName()).append("：").append(snippet(m.result().output())).append('\n');
            }
        }
        return out.toString();
    }

    private static int countMessages(List<SessionEntry> entries, long keepFrom) {
        return (int) entries.stream().filter(e -> e.sequence() >= keepFrom && isMessage(e.event())).count();
    }

    private static boolean isMessage(SessionEvent event) {
        return event instanceof SessionEvent.UserMessage || event instanceof SessionEvent.ToolCallFinished
            || event instanceof SessionEvent.AssistantMessage m && (!m.text().isEmpty() || !m.toolCalls().isEmpty());
    }

    private static String snippet(String text) {
        return text.length() > SNIPPET ? text.substring(0, SNIPPET) + "…" : text;
    }
}
```

对照上面的设计看：

- `startOfLiveHistory`：从最后一次清空，或者上一次压缩保留部分的起点开始，才是这次需要考虑的历史。
- `boundary`：从后往前数消息，数够之后遇到的第一条用户消息就是保留部分的起点。找不到（消息不够多、或者全是一个超长的回合）就不压缩。
- `transcript`：要压缩的部分整理成文字。上一次的摘要也包含在内。
- `summarize`：调用当前模型，取消令牌用 `NONE`（后台任务，用户无法取消它）。空摘要也算失败。
- `isMessage` 的判断和投影保持一致：只有正文或工具调用不为空的助手消息才算一条消息。

#### `CompactionPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/compaction/CompactionPlugin.java
package com.pubbge.liharness.plugins.compaction;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.Sessions;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 每个顶层会话的回合结束后检查消息数，超过阈值就在后台压缩。压缩写入的事件会推送给界面，显示为压缩横幅。
 * 子会话生命周期短，不压缩。
 */
public final class CompactionPlugin implements Plugin {

    @Override
    public String id() {
        return "compaction";
    }

    @Override
    public String description() {
        return "对话过长时把较早的内容压缩成摘要";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Sessions.class, ModelCatalog.class);
    }

    @Override
    public void apply(PluginContext context) {
        CompactionSettings settings = context.config().bind(CompactionSettings.class);
        Sessions sessions = context.service(Sessions.class);
        Compactor compactor = new Compactor(context.service(ModelCatalog.class), settings);
        ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "liharness-compaction");
            thread.setDaemon(true);
            return thread;
        });
        context.onDispose(worker::shutdownNow);
        context.on(SessionEntry.class, entry -> {
            if (entry.event() instanceof SessionEvent.TurnFinished) {
                sessions.find(entry.sessionId())
                    .filter(session -> session.info().parentId() == null)
                    .ifPresent(session -> worker.execute(() -> compactor.compactIfNeeded(session)));
            }
        });
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "compaction";
            }

            @Override
            public Object inspect(String sessionId) {
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("threshold", settings.threshold());
                view.put("keepRecent", settings.keepRecent());
                Session session = sessionId == null ? null : sessions.find(sessionId).orElse(null);
                view.put("messages", session == null ? 0 : session.messages().size());
                view.put("last", session == null ? null : lastCompaction(session));
                return view;
            }
        });
    }

    private static SessionEvent.Compacted lastCompaction(Session session) {
        SessionEvent.Compacted last = null;
        for (SessionEntry entry : session.entries()) {
            if (entry.event() instanceof SessionEvent.Compacted c) {
                last = c;
            } else if (entry.event() instanceof SessionEvent.HistoryCleared) {
                last = null;
            }
        }
        return last;
    }
}
```

- 订阅 `TurnFinished`，只处理顶层会话（`parentId() == null`），交给单线程的 `worker`。
- **单线程**：同一时刻最多一个压缩在进行，不会对同一个会话并发压缩两次。
- `onDispose(worker::shutdownNow)`：插件停用时停止后台线程。
- 观测面板"上下文压缩"显示阈值、当前消息数和最近一次压缩。

### 4. `BuiltinPlugins`

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
@@ -3,6 +3,7 @@
 import com.pubbge.liharness.kernel.Plugin;
 import com.pubbge.liharness.plugins.agentloop.AgentLoopPlugin;
 import com.pubbge.liharness.plugins.calculator.CalculatorPlugin;
+import com.pubbge.liharness.plugins.compaction.CompactionPlugin;
 import com.pubbge.liharness.plugins.filesystem.FilesystemPlugin;
 import com.pubbge.liharness.plugins.guardrails.GuardrailsPlugin;
 import com.pubbge.liharness.plugins.jsonlstore.JsonlStorePlugin;
@@ -39,6 +40,7 @@
             new MemoryPlugin(),
             new TodoPlugin(),
             new SkillsPlugin(),
+            new CompactionPlugin(),
             new BasePromptPlugin(),
             new AgentLoopPlugin());
     }
```

## 前端改动

无。压缩横幅和"上下文压缩"面板已经在前端里了。

## 验证

为了快点看到效果，先把阈值调低。在 `settings.yaml`（`dev` 下是 `~/.liharness-dev/settings.yaml`）里加上：

```yaml
plugins:
  compaction:
    threshold: 6
    keepRecent: 2
```

然后连续问几个问题（用 Mock 模型就行：你好 → 现在几点了 → 帮我算一下 1+2 → 再见）。

- 某个回合结束后，对话里出现压缩横幅，点开看摘要。
- 右侧"上下文压缩"面板显示当前消息数降到了阈值以下。
- 时序图里出现 `Compacted` 事件。
- 刷新页面或重启后端，压缩横幅还在，历史也都在。

用真实模型时，压缩之后问"我们最开始聊的是什么？"，模型能根据摘要回答。

把阈值改回去（或者删掉这几行），通过设置页面或重启让配置生效。

## 常见问题

**压缩之后 DeepSeek 报 400。** 保留部分没有从用户消息开始，把工具调用和结果拆开了。检查 `boundary`。

**横幅里显示"被丢弃（摘要失败，改用滑动窗口）"。** 摘要时模型调用失败了，看后端日志里的警告。

## 小结

压缩是一条追加的事件，投影时用摘要代替较早的内容；原文仍在，可以重复压缩，失败时退化为滑动窗口。

到这里，单个 Agent 的能力已经比较完整了。下一章把 Agent 本身变成可以配置、可以组合的东西：用 md 文件定义角色，一个 Agent 把任务委派给另一个。→ [第 15 章](15-agents.md)。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[13 技能](13-skills.md) · 下一章：[15 多 Agent：角色文件、委派与组合](15-agents.md)
<!-- nav:end -->
