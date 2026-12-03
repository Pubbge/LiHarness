# 13 技能

## 本章目标

**技能**是一份写给模型的操作说明书（`SKILL.md`）：比如"写报告时按什么结构输出""评审代码时检查哪些方面"。用户说"帮我写一份周报"，命中技能 `report` 的触发词，这份说明书就被注入本回合的系统提示词，模型按它的要求输出。

做完之后：第一次启动时，数据目录下自动生成两个示例技能 `report` 和 `code-review`。说"帮我写一份天气汇总报告"，回答上方出现"📦 已注入技能 report"，右侧"技能"面板里 `report` 被点亮，回答按"一句话结论 → 关键数据表格 → 风险 → 下一步"的结构组织。

## 设计

### 渐进式披露

为什么不把所有技能的全文都放进系统提示词？技能多了以后（几十个，每个几百上千字），每次调用都要带上全部内容：贵、慢，而且无关的指令会干扰模型。

所以分两层：

| 层 | 内容 | 什么时候出现在提示词里 |
|---|---|---|
| 清单 | 每个技能一行：名字、用途、触发词 | 一直在（order 300） |
| 全文 | `SKILL.md` 的正文 | 只在本回合被激活时（order 310） |

模型通过清单知道"有哪些技能可用"，用户的输入命中触发词时，全文才进入上下文。这叫**渐进式披露**（progressive disclosure）：不相关的指令从不占用上下文。

### 激活靠触发词，并记进日志

激活的判断是确定性的：用户输入里出现任何一个触发词（不区分大小写）。另一种做法是让模型自己决定加载哪个技能（提供一个 `load_skill` 工具），更灵活但多一次模型调用。我们先用简单的关键词匹配。

激活是一个**事件** `SkillActivated(name, characters)`：

- 技能插件订阅 `UserMessage` 事件，命中触发词时追加 `SkillActivated`；
- 提示词段落渲染时，从会话日志里找"最近一个回合激活了哪些技能"，把它们的全文放进去。

为什么要记成事件，而不是在渲染时现场判断？因为现场判断就得把用户输入再匹配一次，而且界面和时序图需要知道"这一回合注入了哪个技能、多大"。记进日志之后，界面上的"已注入技能"标记、观测面板的点亮状态、提示词段落，都从同一个事实推导出来——还是事件溯源的老思路。

`characters` 记录技能全文的字符数，时序图上可以看出它占了多少上下文。

### 技能文件的格式

```markdown
---
name: report
description: 生成结构化的数据报告或周报。用户要求写报告、做汇总、整理周报时使用。
triggers: 报告, 周报, 汇总, 总结
---

# 数据报告

按以下结构输出 Markdown：
...
```

开头是 YAML front matter（`---` 之间的部分），后面是正文。两种目录布局都支持：`<技能目录>/<名字>/SKILL.md` 或者 `<技能目录>/<名字>.md`。

技能目录就是插件的数据目录：`<数据目录>/plugins/skills/`。目录为空时，复制随应用发布的两个示例技能进去。

## 跟着写

### 1. `plugins/pom.xml`

加上 SnakeYAML，解析 front matter：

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
            <groupId>org.yaml</groupId>
            <artifactId>snakeyaml</artifactId>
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

### 2. `SessionEvent`

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/session/SessionEvent.java
@@ -18,6 +18,10 @@
     }
 
     record UserMessage(String text) implements SessionEvent {
+    }
+
+    /** 输入命中了某个技能的触发词，技能全文会注入本回合的系统提示词。 */
+    record SkillActivated(String name, int characters) implements SessionEvent {
     }
 
     /** 即将调用模型。记录本次调用的上下文构成，供观测使用。 */
```

### 3. 示例技能

把参考答案的 `backend/liharness-plugins/src/main/resources/com/pubbge/liharness/plugins/skills/` 目录（`report/SKILL.md` 和 `code-review/SKILL.md`）复制到相同位置：

```bash
git checkout dev-testing-1203 -- backend/liharness-plugins/src/main/resources/com/pubbge/liharness/plugins/skills
```

资源路径和 `SkillFiles` 类的包名一致，用 `SkillFiles.class.getResourceAsStream("report/SKILL.md")` 这种相对路径就能读到。

```markdown
---
name: report
description: 生成结构化的数据报告或周报。用户要求写报告、做汇总、整理周报时使用。
triggers: 报告, 周报, 汇总, 总结
---

# 数据报告

按以下结构输出 Markdown：

1. **一句话结论**：先给判断，再给论据。
2. **关键数据**：用表格呈现，数字保留一位小数。
3. **风险与缺口**：没有经过验证的信息要明确标注"未验证"。
4. **下一步**：最多三条，每条都可以执行。

要求：

- 数据一律来自工具的结果，不编造数字；
- 工具没有覆盖到的数据写"数据缺失"，不要猜。
```

### 4. `plugins/skills`

#### `Skill`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/skills/Skill.java
package com.pubbge.liharness.plugins.skills;

import java.util.List;
import java.util.Locale;

/**
 * 一个技能：front matter 中的 name、description、triggers，加上正文指令。
 *
 * @param triggers 输入中出现任意一个词时激活本技能，不区分大小写
 */
record Skill(String name, String description, List<String> triggers, String body) {

    boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return triggers.stream().anyMatch(t -> !t.isBlank() && lower.contains(t.toLowerCase(Locale.ROOT)));
    }
}
```

#### `SkillFiles`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/skills/SkillFiles.java
package com.pubbge.liharness.plugins.skills;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.yaml.snakeyaml.Yaml;

/**
 * 读取技能目录。支持两种布局：{@code <目录>/<技能名>/SKILL.md} 和 {@code <目录>/<技能名>.md}。
 * 技能目录为空时，先把随应用发布的示例技能复制进去。
 */
final class SkillFiles {

    private static final System.Logger LOG = System.getLogger(SkillFiles.class.getName());
    private static final List<String> SAMPLES = List.of("report", "code-review");

    private SkillFiles() {
    }

    static List<Skill> load(Path directory) {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<Skill> skills = new ArrayList<>();
        try (Stream<Path> entries = Files.list(directory)) {
            for (Path entry : entries.sorted().toList()) {
                Path file = Files.isDirectory(entry) ? entry.resolve("SKILL.md") : entry;
                if (Files.isRegularFile(file) && file.toString().endsWith(".md")) {
                    String fallback = Files.isDirectory(entry) ? entry.getFileName().toString()
                        : entry.getFileName().toString().replaceFirst("\\.md$", "");
                    try {
                        skills.add(parse(Files.readString(file, StandardCharsets.UTF_8), fallback));
                    } catch (RuntimeException e) {
                        LOG.log(Level.WARNING, "跳过无法解析的技能 " + file + "：" + e.getMessage());
                    }
                }
            }
        } catch (IOException e) {
            LOG.log(Level.WARNING, "无法读取技能目录 " + directory + "：" + e.getMessage());
        }
        return skills;
    }

    static Skill parse(String content, String fallbackName) {
        String text = content.replace("\r\n", "\n");
        Map<?, ?> meta = Map.of();
        String body = text;
        if (text.startsWith("---\n")) {
            int end = text.indexOf("\n---", 4);
            if (end > 0) {
                Object loaded = new Yaml().load(text.substring(4, end));
                meta = loaded instanceof Map<?, ?> map ? map : Map.of();
                int bodyStart = text.indexOf('\n', end + 4);
                body = bodyStart < 0 ? "" : text.substring(bodyStart + 1);
            }
        }
        Object name = meta.get("name");
        Object description = meta.get("description");
        return new Skill(name == null ? fallbackName : String.valueOf(name).strip(),
            description == null ? "" : String.valueOf(description).strip(),
            triggers(meta.get("triggers")), body.strip());
    }

    /** 首次使用时放入示例技能，用户可以照着修改或删除。目录里已有任何内容时不做任何事。 */
    static void installSamples(Path directory) {
        try {
            if (Files.isDirectory(directory)) {
                try (Stream<Path> existing = Files.list(directory)) {
                    if (existing.findAny().isPresent()) {
                        return;
                    }
                }
            }
            for (String sample : SAMPLES) {
                try (InputStream in = SkillFiles.class.getResourceAsStream(sample + "/SKILL.md")) {
                    if (in != null) {
                        Path target = directory.resolve(sample).resolve("SKILL.md");
                        Files.createDirectories(target.getParent());
                        Files.write(target, in.readAllBytes());
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("无法创建技能目录 " + directory, e);
        }
    }

    private static List<String> triggers(Object value) {
        if (value instanceof Collection<?> items) {
            return items.stream().map(String::valueOf).map(String::strip).filter(s -> !s.isEmpty()).toList();
        }
        if (value == null) {
            return List.of();
        }
        return Stream.of(String.valueOf(value).split("[,，]")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }
}
```

- **`installSamples` 只在目录为空时复制**：用户删掉了某个示例技能，不会被重新复制回来；用户改过的示例也不会被覆盖。
- `parse`：front matter 解析失败（没有结束的 `---`）时，整个文件当作正文；没写 `name` 用目录名或文件名。
- `triggers` 支持 YAML 列表和逗号分隔的字符串两种写法（中英文逗号都行）：用户手写时两种都很常见。
- 单个技能文件解析失败只跳过它并记录日志。

#### `SkillsPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/skills/SkillsPlugin.java
package com.pubbge.liharness.plugins.skills;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.Sessions;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 技能的渐进式披露：系统提示词里始终只有技能清单（名字和用途），用户输入命中某个技能的触发词时，
 * 记一条 {@link SessionEvent.SkillActivated}，本回合的系统提示词再加上这个技能的全文。
 * 不相关的指令从不占用上下文。
 *
 * <p>技能目录就是本插件的数据目录（{@code <数据目录>/plugins/skills/}），每个技能一个子目录，
 * 里面放 SKILL.md。修改技能文件后重新启用本插件即可生效。
 */
public final class SkillsPlugin implements Plugin {

    @Override
    public String id() {
        return "skills";
    }

    @Override
    public String description() {
        return "按需加载 SKILL.md 技能说明";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Sessions.class);
    }

    @Override
    public void apply(PluginContext context) {
        Path directory = context.dataDirectory();
        SkillFiles.installSamples(directory);
        Map<String, Skill> skills = new LinkedHashMap<>();
        SkillFiles.load(directory).forEach(skill -> skills.put(skill.name(), skill));
        Sessions sessions = context.service(Sessions.class);

        context.on(SessionEntry.class, entry -> {
            if (entry.event() instanceof SessionEvent.UserMessage user) {
                sessions.find(entry.sessionId()).ifPresent(session -> activate(session, user.text(), skills));
            }
        });
        context.register(ExtensionPoints.PROMPT_SECTION, new Catalog(skills));
        context.register(ExtensionPoints.PROMPT_SECTION, new ActiveSkills(skills));
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "skills";
            }

            @Override
            public Object inspect(String sessionId) {
                Set<String> active = sessionId == null ? Set.of()
                    : sessions.find(sessionId).map(SkillsPlugin::activatedInLatestTurn).orElse(Set.of());
                return skills.values().stream().map(s -> Map.of("name", s.name(), "description", s.description(),
                    "triggers", s.triggers(), "active", active.contains(s.name()))).toList();
            }
        });
    }

    private static void activate(Session session, String input, Map<String, Skill> skills) {
        for (Skill skill : skills.values()) {
            if (skill.matches(input)) {
                session.append(new SessionEvent.SkillActivated(skill.name(), skill.body().length()), null);
            }
        }
    }

    /** 最近一个回合激活的技能。 */
    static Set<String> activatedInLatestTurn(Session session) {
        List<SessionEntry> entries = session.entries();
        List<String> names = new ArrayList<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            SessionEvent event = entries.get(i).event();
            if (event instanceof SessionEvent.SkillActivated activated) {
                names.add(activated.name());
            } else if (event instanceof SessionEvent.TurnStarted) {
                break;
            }
        }
        return Set.copyOf(names);
    }

    /** 第一层：技能清单常驻系统提示词。 */
    private record Catalog(Map<String, Skill> skills) implements PromptSection {

        @Override
        public String name() {
            return "skill-catalog";
        }

        @Override
        public int order() {
            return 300;
        }

        @Override
        public Optional<String> render(PromptContext context) {
            if (skills.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of("可用技能（用户的输入命中触发词时会自动加载全文）：\n" + skills.values().stream()
                .map(s -> "- " + s.name() + "：" + s.description() + "（触发词：" + String.join("、", s.triggers()) + "）")
                .collect(Collectors.joining("\n")));
        }
    }

    /** 第二层：本回合激活的技能全文。 */
    private record ActiveSkills(Map<String, Skill> skills) implements PromptSection {

        @Override
        public String name() {
            return "active-skills";
        }

        @Override
        public int order() {
            return 310;
        }

        @Override
        public Optional<String> render(PromptContext context) {
            String text = activatedInLatestTurn(context.session()).stream()
                .map(skills::get)
                .filter(s -> s != null)
                .map(s -> "[已激活技能 " + s.name() + "]\n" + s.body())
                .collect(Collectors.joining("\n\n"));
            return text.isEmpty() ? Optional.empty() : Optional.of(text);
        }
    }
}
```

- `requires()` 声明 `Sessions`：订阅到 `UserMessage` 后要通过会话 id 找到会话，才能追加 `SkillActivated`。
- **在事件监听器里追加事件**：`UserMessage` 是在持有会话锁的线程上发布的，监听器在同一个线程里再 `append`，`synchronized` 是可重入的，没有问题。`SkillActivated` 会紧跟在 `UserMessage` 后面、Agent 开始之前写入。
- `activatedInLatestTurn`：从日志末尾往回找，直到遇到 `TurnStarted`，这之间的 `SkillActivated` 就是本回合激活的技能。
- 两个段落用 record 实现：它们只持有技能表，没有别的状态。
- 修改技能文件后，重新启用 `skills` 插件即可生效（`apply` 会重新读取目录）。

### 5. `BuiltinPlugins`

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
@@ -11,6 +11,7 @@
 import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
 import com.pubbge.liharness.plugins.prompt.BasePromptPlugin;
 import com.pubbge.liharness.plugins.shell.ShellPlugin;
+import com.pubbge.liharness.plugins.skills.SkillsPlugin;
 import com.pubbge.liharness.plugins.time.TimePlugin;
 import com.pubbge.liharness.plugins.todo.TodoPlugin;
 import com.pubbge.liharness.plugins.weather.WeatherPlugin;
@@ -37,6 +38,7 @@
             new WebPlugin(),
             new MemoryPlugin(),
             new TodoPlugin(),
+            new SkillsPlugin(),
             new BasePromptPlugin(),
             new AgentLoopPlugin());
     }
```

## 前端改动

无。

## 验证

1. 启动后查看 `~/.liharness-dev/plugins/skills/`，有 `report` 和 `code-review` 两个目录。
2. 说"帮我写一份天气汇总报告"：
   - 回答上方出现"📦 已注入技能 report"；
   - 右侧"技能"面板里 `report` 被点亮；
   - 时序图里 `SkillActivated` 事件显示注入了多少字；
   - 用真实模型时，回答按技能要求的结构组织。
3. 新建一个自己的技能，比如 `~/.liharness-dev/plugins/skills/translate.md`：

   ```markdown
   ---
   name: translate
   description: 中英互译
   triggers: 翻译, translate
   ---
   把用户给出的文字翻译成另一种语言（中文译英文，英文译中文）。只输出译文，保留原文的格式。
   ```

   用 curl 重新启用 `skills` 插件（先停用再启用），然后说"翻译一下：今天天气不错"。

## 常见问题

**技能面板是空的。** 检查资源文件是否复制到了 `src/main/resources/com/pubbge/liharness/plugins/skills/` 下；打包后可以用 `unzip -l` 看看 jar 里有没有。

**命中了触发词但没有注入。** 检查 `ActiveSkills.render` 是否能在日志里找到本回合的 `SkillActivated`：它要在 `TurnStarted` 之后。

## 小结

技能是按需注入的说明书：清单常驻、全文按需，激活记为事件。它完全建立在已有的扩展点（提示词段落）和事件机制上，没有改动内核。

对话越来越长之后，每次调用都要带上全部历史，上下文会越来越大。→ [第 14 章](14-compaction.md)：上下文压缩。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[12 系统提示词、记忆与待办](12-prompt-memory-todo.md) · 下一章：[14 上下文压缩](14-compaction.md)
<!-- nav:end -->
