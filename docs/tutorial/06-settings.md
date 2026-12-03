# 06 配置文件与设置页

## 本章目标

让插件有配置，并且配置能在界面上修改：

- 所有非敏感配置放在 `settings.yaml`：用哪个默认模型、停用了哪些插件、每个插件自己的参数；
- API Key 等密钥放在单独的 `.credentials.yaml`，文件权限只有当前用户可读写；
- 插件通过 `PluginConfig` 读取自己那一节配置；**配置变化时，内核自动重新应用这个插件**；
- 前端加上设置页：添加 / 编辑模型服务商、填写 Key、测试连接；输入框旁边可以切换模型和推理强度。

做完之后：不设环境变量启动应用，打开设置 → 模型，给 DeepSeek 填上 Key，点"测试连接"成功；回到对话，模型选择器里选 `deepseek-chat`，提问就用真实模型回答了。重启应用，这些设置都还在。

## 设计

### 两个文件

```
<数据目录>/
├── settings.yaml          # 可以分享、可以同步
├── .credentials.yaml      # 密钥，权限 600
└── plugins/<插件 id>/     # 每个插件专属的数据目录（下一章开始用）
```

数据目录在 `dev` profile 下是 `~/.liharness-dev`；桌面应用启动时是应用数据目录（macOS 上是 `~/Library/Application Support/com.pubbge.liharness`）。

`settings.yaml` 的结构：

```yaml
defaultModel: deepseek/deepseek-chat   # 当前使用的模型
disabledPlugins: [weather]             # 被用户停用的插件
plugins:                               # 每个插件一节，键是插件 id
  openai:
    reasoningEffort: medium
    providers:
      - id: deepseek
        name: DeepSeek
        baseUrl: https://api.deepseek.com
        apiKeyEnv: DEEPSEEK_API_KEY
        models: [deepseek-chat, deepseek-reasoner]
```

`.credentials.yaml` 是扁平的键值，键以插件 id 开头：

```yaml
openai.deepseek: sk-xxxx
```

**为什么密钥要单独放？**

- `settings.yaml` 可能被分享给别人排查问题、被同步到云盘、被提交到 git；
- 后面[第 10 章](10-files-and-web.md) Agent 会有读文件的工具，`settings.yaml` 在数据目录里，难保不被读到；而凭据文件对工具不可见；
- 单独一个文件，可以单独设置权限（只有当前用户可读写），写入时也不会因为改了别的配置而把密钥一起改乱。

配置里需要引用密钥时，用占位符：`${credential:mcp.github}` 或 `${env:GITHUB_TOKEN}`。[第 16 章](16-mcp.md)配置 MCP 服务器时会用到。

### 插件怎么读配置：`PluginConfig`

```java
OpenAiSettings settings = context.config().bind(OpenAiSettings.class);
```

`bind` 把 `plugins.<插件 id>` 这一节整个绑定到一个 record 上，字段缺失时为 null，未知字段忽略。插件在 record 的紧凑构造器里给缺失的字段补默认值。

为什么不提供 `getString("key")`、`getInt("key")` 这样的方法？绑定到 record 有几个好处：配置的结构一眼就能看出来（就是 record 的定义）；类型由编译器检查；默认值集中在一个地方。

`resolve(text)` 替换占位符。**`bind` 不会自动替换**：插件在真正用到某个值时才调用 `resolve`。这样配置里一个密钥缺失，只会让用到它的那一项失败，不会让整个插件启动失败。

### 配置变化时重新应用插件

插件只在 `apply` 里读一次配置。配置变了怎么办？内核的做法很简单：**停用这个插件，再重新应用一次**。

```mermaid
sequenceDiagram
    participant UI as 设置页
    participant MC as ModelController
    participant E as PluginConfigEditor
    participant SF as SettingsFile
    participant PH as PluginHost
    participant OP as openai 插件
    UI->>MC: PUT /api/models/providers/deepseek
    MC->>E: update("openai", 修改 providers)
    E->>SF: 写入 plugins.openai
    E->>PH: reloadSettings()
    PH->>PH: 比较每个插件当前配置与上次应用时的配置
    PH->>OP: 有变化：停用（撤销全部服务商）
    PH->>OP: 重新 apply（按新配置注册服务商）
```

这就是上一章"停用时自动撤销"带来的好处：重新加载一个插件不需要它配合写任何代码。用户用编辑器直接改了 `settings.yaml`，调用一次 `reloadSettings()` 也是同样的效果。

### 默认模型

`ModelCatalog.defaultModel()` 的规则变成：

1. `settings.yaml` 里的 `defaultModel` 可用，就用它；
2. 否则选第一个可用服务商的第一个模型，Mock 排在最后。

`configurationProblem()` 告诉界面"你配置的默认模型为什么不能用"（比如"DeepSeek：还没有填写 API Key"），界面上显示在输入框上方。

## 跟着写

### 1. `runtime/pom.xml`

加上 Jackson（绑定配置）和 SnakeYAML（读写 YAML）：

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

    <artifactId>liharness-runtime</artifactId>
    <name>LiHarness Runtime</name>
    <description>插件宿主与内核服务。纯 Java。</description>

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

### 2. `api`

#### `kernel/Credentials`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/Credentials.java
package com.pubbge.liharness.kernel;

import java.util.Optional;

/**
 * 访问外部服务的密钥，例如模型服务商的 API Key、MCP 服务器的访问令牌。由内核提供。
 *
 * <p>密钥与 settings.yaml 分开保存在仅当前用户可读的文件中：settings.yaml 可能被分享、同步，
 * 也可能被 Agent 的工具读取，而密钥文件对工具不可见。
 *
 * <p>键由插件自行约定，以插件 id 为前缀，例如 {@code openai.deepseek}、{@code mcp.github}。
 */
public interface Credentials {

    Optional<String> find(String key);

    void save(String key, String value);

    void remove(String key);
}
```

作为一个**服务**由内核提供，插件需要时在 `requires()` 里声明。

#### `kernel/PluginConfig`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/PluginConfig.java
package com.pubbge.liharness.kernel;

/**
 * 插件的配置节。配置变化时内核会重新应用插件，所以插件只需在 {@link Plugin#apply} 中读取。
 *
 * <p>配置中可以用 {@code ${credential:键}} 引用 {@link Credentials} 中的密钥，用 {@code ${env:变量名}} 引用环境变量。
 * {@link #bind} 不会替换它们；插件在真正使用某个值时调用 {@link #resolve}，这样一项缺失不会拖累其他项。
 */
public interface PluginConfig {

    /** 这一节不存在或为空。 */
    boolean isEmpty();

    /**
     * 把整节配置绑定到 record 上。缺失的字段为 null 或基本类型的零值，未知字段忽略。
     *
     * @throws ConfigurationException 配置与类型不匹配
     */
    <T> T bind(Class<T> type);

    /**
     * 替换文本中的占位符。
     *
     * @throws ConfigurationException 引用的密钥或环境变量不存在，消息中给出缺少的名字
     */
    String resolve(String text);
}
```

#### `kernel/PluginContext`

加上 `config()` 和 `dataDirectory()`：

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/PluginContext.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/PluginContext.java
@@ -1,5 +1,6 @@
 package com.pubbge.liharness.kernel;
 
+import java.nio.file.Path;
 import java.util.function.Consumer;
 
 /**
@@ -38,4 +39,10 @@
 
     /** 登记插件停用时要执行的清理，例如关闭线程池、断开外部连接。 */
     void onDispose(Runnable cleanup);
+
+    /** 本插件的配置，即 settings.yaml 中 {@code plugins.<id>} 这一节。 */
+    PluginConfig config();
+
+    /** 本插件专属的数据目录，首次调用时创建。 */
+    Path dataDirectory();
 }
```

`dataDirectory()` 是插件存放自己数据的地方（`<数据目录>/plugins/<插件 id>/`），第一次调用时创建。下一章会话存储插件把会话文件放在这里。

#### `kernel/Plugin`

`id()` 的注释补上"也是配置键"：

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/Plugin.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/Plugin.java
@@ -9,7 +9,7 @@
  */
 public interface Plugin {
 
-    /** 全局唯一。 */
+    /** 全局唯一，同时也是 settings.yaml 中 {@code plugins} 下的配置键。 */
     String id();
 
     /** 给界面展示的一句话说明。 */
```

#### `llm/ModelCatalog`

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelCatalog.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelCatalog.java
@@ -2,6 +2,7 @@
 
 import com.pubbge.liharness.kernel.ConfigurationException;
 import java.util.List;
+import java.util.Optional;
 
 /** 汇总所有已注册的模型服务商，把 {@link ModelId} 解析成可调用的模型。由内核提供。 */
 public interface ModelCatalog {
@@ -9,11 +10,14 @@
     List<ModelProvider> providers();
 
     /**
-     * 当前使用的模型：第一个可用服务商的第一个模型，Mock 排在最后。
+     * 当前使用的模型：settings.yaml 中的 defaultModel；它不可用时依次尝试其他可用服务商的模型，Mock 排在最后。
      *
      * @throws ConfigurationException 没有任何可用的模型
      */
     ModelId defaultModel();
+
+    /** 配置的默认模型为什么不能用，例如缺少 API Key；可以用时为 empty。 */
+    Optional<String> configurationProblem();
 
     /**
      * @throws ConfigurationException 服务商或模型不存在，或服务商不可用
```

### 3. `runtime/config`：读写配置文件

#### `YamlFiles`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/config/YamlFiles.java
package com.pubbge.liharness.runtime.config;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.Map;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

/** YAML 文件的读取与原子写入。 */
final class YamlFiles {

    private YamlFiles() {
    }

    /** 文件不存在或为空时返回空 Map。 */
    static Map<String, Object> read(Path path) {
        if (!Files.exists(path)) {
            return new LinkedHashMap<>();
        }
        try {
            Object loaded = new Yaml().load(Files.readString(path, StandardCharsets.UTF_8));
            if (loaded == null) {
                return new LinkedHashMap<>();
            }
            if (!(loaded instanceof Map<?, ?> map)) {
                throw new ConfigurationException(path + " 的顶层必须是键值对");
            }
            return stringKeys(map);
        } catch (YAMLException e) {
            throw new ConfigurationException(path + " 不是合法的 YAML：" + e.getMessage(), e);
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取 " + path, e);
        }
    }

    /** 先写临时文件再整体替换，写到一半崩溃也不会留下残缺的文件。 */
    static void write(Path path, Map<String, Object> content, boolean ownerOnly) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setAllowUnicode(true);
        String text = content.isEmpty() ? "" : new Yaml(options).dump(content);
        try {
            Files.createDirectories(path.toAbsolutePath().getParent());
            Path temp = Files.createTempFile(path.toAbsolutePath().getParent(), path.getFileName().toString(), ".tmp");
            if (ownerOnly) {
                restrictToOwner(temp);
            }
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("无法写入 " + path, e);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> stringKeys(Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        map.forEach((k, v) -> out.put(String.valueOf(k), v instanceof Map<?, ?> m ? stringKeys(m) : v));
        return out;
    }

    private static void restrictToOwner(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Windows 等不支持 POSIX 权限的文件系统，依赖用户目录本身的访问控制
        }
    }
}
```

**原子写入。** 直接覆盖写文件时，如果写到一半进程崩溃或断电，留下的是一个残缺的文件，下次启动读不出来，用户的全部配置就丢了。正确的做法是：先写到同目录下的临时文件，写完后用 `Files.move(..., ATOMIC_MOVE)` 整体替换。重命名在同一个文件系统上是原子操作，任何时刻文件要么是旧内容，要么是新内容。

临时文件必须和目标文件**在同一个目录**：跨文件系统的移动不是原子的（实际是复制 + 删除）。少数文件系统不支持原子移动，退而用普通移动。

**权限。** 凭据文件写入前先把临时文件的权限设为 `rw-------`（600），再写内容。顺序很重要：先写内容再改权限，中间有一个短暂的窗口期别人可以读到。Windows 不支持 POSIX 权限，跳过（用户目录本身有访问控制）。

**`stringKeys`**：YAML 里的键不一定是字符串（`1: foo` 的键是整数），统一转成字符串，递归处理嵌套的 Map。

#### `Settings`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/config/Settings.java
package com.pubbge.liharness.runtime.config;

import java.util.Map;
import java.util.Set;

/**
 * settings.yaml 的内容。
 *
 * @param defaultModel    {@code 服务商/模型}，可以为 null
 * @param disabledPlugins 被用户停用的插件 id
 * @param plugins         插件 id 到其配置节的映射
 */
public record Settings(String defaultModel, Set<String> disabledPlugins, Map<String, Map<String, Object>> plugins) {

    public static final Settings EMPTY = new Settings(null, Set.of(), Map.of());

    public Settings {
        disabledPlugins = disabledPlugins == null ? Set.of() : Set.copyOf(disabledPlugins);
        plugins = plugins == null ? Map.of() : Map.copyOf(plugins);
    }

    /** 某个插件的配置节；没有时为空 Map。 */
    public Map<String, Object> plugin(String id) {
        return plugins.getOrDefault(id, Map.of());
    }
}
```

#### `SettingsFile`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/config/SettingsFile.java
package com.pubbge.liharness.runtime.config;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * {@code <home>/settings.yaml} 的读写。文件不存在时视为 {@link Settings#EMPTY}。
 *
 * <p>线程安全。读取结果按文件修改时间缓存，用户用编辑器改过文件后下次读取即可看到。
 * 通过本类写入时会重新排版整个文件，手写的注释不会保留。
 */
public final class SettingsFile {

    private final Path path;
    private Settings cached;
    private FileTime cachedTime;

    public SettingsFile(Path path) {
        this.path = path;
    }

    public Path path() {
        return path;
    }

    /**
     * @throws ConfigurationException 文件不是合法的 YAML，或字段类型不对
     */
    public synchronized Settings read() {
        FileTime time = modifiedTime();
        if (cached != null && Objects.equals(time, cachedTime)) {
            return cached;
        }
        cached = parse(YamlFiles.read(path));
        cachedTime = time;
        return cached;
    }

    public void writeDefaultModel(String model) {
        update(root -> {
            if (model == null) {
                root.remove("defaultModel");
            } else {
                root.put("defaultModel", model);
            }
        });
    }

    public void writePluginEnabled(String pluginId, boolean enabled) {
        update(root -> {
            Set<String> disabled = new LinkedHashSet<>(strings(root.get("disabledPlugins"), "disabledPlugins"));
            if (enabled) {
                disabled.remove(pluginId);
            } else {
                disabled.add(pluginId);
            }
            if (disabled.isEmpty()) {
                root.remove("disabledPlugins");
            } else {
                root.put("disabledPlugins", new ArrayList<>(disabled));
            }
        });
    }

    /** 替换某个插件的整节配置；传入空 Map 时删除这一节。 */
    public void writePluginConfig(String pluginId, Map<String, Object> config) {
        update(root -> {
            Map<String, Object> plugins = section(root.get("plugins"), "plugins");
            if (config.isEmpty()) {
                plugins.remove(pluginId);
            } else {
                plugins.put(pluginId, new LinkedHashMap<>(config));
            }
            if (plugins.isEmpty()) {
                root.remove("plugins");
            } else {
                root.put("plugins", plugins);
            }
        });
    }

    private synchronized void update(Consumer<Map<String, Object>> change) {
        Map<String, Object> root = YamlFiles.read(path);
        change.accept(root);
        YamlFiles.write(path, root, false);
        cached = null;
    }

    private FileTime modifiedTime() {
        try {
            return Files.exists(path) ? Files.getLastModifiedTime(path) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static Settings parse(Map<String, Object> root) {
        Object model = root.get("defaultModel");
        if (model != null && !(model instanceof String)) {
            throw new ConfigurationException("settings.yaml 中的 defaultModel 应为 服务商/模型 形式的字符串");
        }
        Map<String, Map<String, Object>> plugins = new LinkedHashMap<>();
        section(root.get("plugins"), "plugins").forEach((id, value) -> plugins.put(id, section(value, "plugins." + id)));
        String defaultModel = model == null || ((String) model).isBlank() ? null : ((String) model).trim();
        return new Settings(defaultModel, Set.copyOf(strings(root.get("disabledPlugins"), "disabledPlugins")), plugins);
    }

    private static Map<String, Object> section(Object value, String name) {
        if (value == null) {
            return new LinkedHashMap<>();
        }
        if (value instanceof Map<?, ?> map) {
            return YamlFiles.stringKeys(map);
        }
        throw new ConfigurationException("settings.yaml 中的 " + name + " 应为键值对");
    }

    private static List<String> strings(Object value, String name) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof Collection<?> items) {
            return items.stream().map(String::valueOf).toList();
        }
        throw new ConfigurationException("settings.yaml 中的 " + name + " 应为列表");
    }
}
```

- **按修改时间缓存。** `read()` 被调用得很频繁（每次提问都要查默认模型），每次都解析 YAML 太浪费。缓存读取结果，文件的修改时间变了才重新解析。这样用户用编辑器改了文件，下次读取就能看到。
- **写入时先读后改再写**，在 `synchronized` 里完成，避免两个请求同时修改时互相覆盖。
- **写入会重新排版**：SnakeYAML 不保留注释和格式。注释里写明了这一点。要保留注释需要一个能做"往返编辑"的 YAML 库，代价不小，以后再说。
- 解析时对类型做检查，错误信息说明"哪个字段应该是什么"。

#### `CredentialsFile`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/config/CredentialsFile.java
package com.pubbge.liharness.runtime.config;

import com.pubbge.liharness.kernel.Credentials;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * 内核提供的 {@link Credentials}，存放在 {@code <home>/.credentials.yaml}，每次写入都把权限设为仅当前用户可读写。
 *
 * <p>线程安全。每次读取都直接读文件，用户手动编辑后立即生效。
 */
public final class CredentialsFile implements Credentials {

    private final Path path;

    public CredentialsFile(Path path) {
        this.path = path;
    }

    public Path path() {
        return path;
    }

    @Override
    public synchronized Optional<String> find(String key) {
        Object value = YamlFiles.read(path).get(key);
        return value == null || String.valueOf(value).isBlank() ? Optional.empty() : Optional.of(String.valueOf(value));
    }

    @Override
    public synchronized void save(String key, String value) {
        Map<String, Object> all = YamlFiles.read(path);
        all.put(key, value);
        YamlFiles.write(path, all, true);
    }

    @Override
    public synchronized void remove(String key) {
        Map<String, Object> all = YamlFiles.read(path);
        if (all.remove(key) != null) {
            YamlFiles.write(path, all, true);
        }
    }
}
```

不缓存，每次直接读文件：凭据读取不频繁，而且用户手动编辑后应该立即生效。写入时 `ownerOnly = true`。

#### `MapPluginConfig`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/config/MapPluginConfig.java
package com.pubbge.liharness.runtime.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.Credentials;
import com.pubbge.liharness.kernel.PluginConfig;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 以 YAML 解析出的 Map 为数据源的 {@link PluginConfig}，按 record 的组件名绑定字段。 */
public final class MapPluginConfig implements PluginConfig {

    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(credential|env):([^}]+)}");

    private final String pluginId;
    private final Map<String, Object> values;
    private final Credentials credentials;
    private final Function<String, String> environment;

    public MapPluginConfig(String pluginId, Map<String, Object> values, Credentials credentials,
            Function<String, String> environment) {
        this.pluginId = pluginId;
        this.values = values == null ? Map.of() : values;
        this.credentials = credentials;
        this.environment = environment;
    }

    @Override
    public boolean isEmpty() {
        return values.isEmpty();
    }

    @Override
    public <T> T bind(Class<T> type) {
        try {
            return MAPPER.convertValue(values, type);
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("插件 " + pluginId + " 的配置格式不对：" + e.getMessage(), e);
        }
    }

    @Override
    public String resolve(String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(2).trim();
            boolean isCredential = matcher.group(1).equals("credential");
            String value = isCredential ? credentials.find(name).orElse(null) : environment.apply(name);
            if (value == null || value.isBlank()) {
                throw new ConfigurationException(isCredential ? "缺少凭据 " + name : "缺少环境变量 " + name);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString();
    }
}
```

- **`convertValue`**：Jackson 可以直接把 Map 转成任意类型，不需要先序列化成 JSON 字符串再解析。关闭 `FAIL_ON_UNKNOWN_PROPERTIES`，配置里多写了字段不会报错（比如旧版本的配置）。
- **占位符替换用 `Matcher.appendReplacement`**：一边查找一边构建结果。替换值要经过 `Matcher.quoteReplacement`，否则值里的 `$` 和 `\` 会被当成正则的特殊字符（API Key 里完全可能有 `$`）。
- 环境变量同样通过 `Function<String, String>` 注入，方便测试。

### 4. `runtime/kernel`：配置接入插件宿主

#### `ScopedPluginContext`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/ScopedPluginContext.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/ScopedPluginContext.java
@@ -4,8 +4,13 @@
 import com.pubbge.liharness.kernel.ExtensionPoint;
 import com.pubbge.liharness.kernel.Extensions;
 import com.pubbge.liharness.kernel.Plugin;
+import com.pubbge.liharness.kernel.PluginConfig;
 import com.pubbge.liharness.kernel.PluginContext;
 import com.pubbge.liharness.kernel.Registration;
+import java.io.IOException;
+import java.io.UncheckedIOException;
+import java.nio.file.Files;
+import java.nio.file.Path;
 import java.util.HashSet;
 import java.util.Set;
 import java.util.function.Consumer;
@@ -18,15 +23,19 @@
     private final ExtensionRegistry extensions;
     private final ServiceRegistry services;
     private final EventBus events;
+    private final PluginConfig config;
+    private final Path dataDirectory;
     private final Set<Class<?>> provided = new HashSet<>();
 
     ScopedPluginContext(Plugin plugin, PluginScope scope, ExtensionRegistry extensions, ServiceRegistry services,
-            EventBus events) {
+            EventBus events, PluginConfig config, Path dataDirectory) {
         this.plugin = plugin;
         this.scope = scope;
         this.extensions = extensions;
         this.services = services;
         this.events = events;
+        this.config = config;
+        this.dataDirectory = dataDirectory;
     }
 
     @Override
@@ -71,6 +80,20 @@
         scope.track(cleanup::run);
     }
 
+    @Override
+    public PluginConfig config() {
+        return config;
+    }
+
+    @Override
+    public Path dataDirectory() {
+        try {
+            return Files.createDirectories(dataDirectory);
+        } catch (IOException e) {
+            throw new UncheckedIOException("无法创建插件数据目录 " + dataDirectory, e);
+        }
+    }
+
     /** 本插件提供过的服务类型，宿主据此找出依赖它的插件。 */
     Set<Class<?>> providedServices() {
         synchronized (provided) {
```

#### `PluginHost`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/PluginHost.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/PluginHost.java
@@ -1,17 +1,23 @@
 package com.pubbge.liharness.runtime.kernel;
 
+import com.pubbge.liharness.kernel.Credentials;
 import com.pubbge.liharness.kernel.Plugin;
 import com.pubbge.liharness.kernel.Registration;
+import com.pubbge.liharness.runtime.config.MapPluginConfig;
+import com.pubbge.liharness.runtime.config.Settings;
+import com.pubbge.liharness.runtime.config.SettingsFile;
 import java.lang.System.Logger.Level;
+import java.nio.file.Path;
 import java.util.ArrayList;
 import java.util.Collections;
 import java.util.LinkedHashMap;
 import java.util.List;
 import java.util.Map;
+import java.util.Objects;
 import java.util.Set;
 
 /**
- * 管理插件的生命周期：安装、按依赖启动、停用。
+ * 管理插件的生命周期：安装、按依赖启动、停用、配置变化时重新应用。
  *
  * <p>状态只在持有锁时变更。依赖的服务出现或消失时自动启停相关插件：停用一个插件前，
  * 先停掉会因此失去依赖的插件；全部关闭时按启动的逆序进行。
@@ -26,6 +32,9 @@
     private final ExtensionRegistry extensions;
     private final ServiceRegistry services;
     private final EventBus events;
+    private final SettingsFile settings;
+    private final Credentials credentials;
+    private final Path dataRoot;
     private final Registration serviceWatch;
 
     private final Object lock = new Object();
@@ -34,15 +43,19 @@
     private boolean reconciling;
     private boolean dirty;
 
-    public PluginHost(ExtensionRegistry extensions, ServiceRegistry services, EventBus events) {
+    public PluginHost(ExtensionRegistry extensions, ServiceRegistry services, EventBus events, SettingsFile settings,
+            Credentials credentials, Path dataRoot) {
         this.extensions = extensions;
         this.services = services;
         this.events = events;
+        this.settings = settings;
+        this.credentials = credentials;
+        this.dataRoot = dataRoot;
         this.serviceWatch = events.subscribe(ServiceRegistry.ServiceChanged.class, changed -> reconcile());
     }
 
     /**
-     * 安装插件。依赖已满足时立即应用。
+     * 安装插件。若未在 settings.yaml 中被停用且依赖已满足，立即应用。
      *
      * @throws IllegalStateException 已有同 id 的插件
      */
@@ -53,18 +66,19 @@
             }
             Entry entry = new Entry(plugin);
             entries.put(plugin.id(), entry);
-            entry.state = PluginState.WAITING;
+            entry.state = readSettings().disabledPlugins().contains(plugin.id()) ? PluginState.DISABLED : PluginState.WAITING;
             announce(entry);
         }
         reconcile();
     }
 
     /**
-     * 启用。失败过的插件也会重新尝试。
+     * 启用并保存到 settings.yaml。失败过的插件也会重新尝试。
      *
      * @throws IllegalArgumentException 没有这个插件
      */
     public PluginStatus enable(String pluginId) {
+        settings.writePluginEnabled(pluginId, true);
         synchronized (lock) {
             Entry entry = entry(pluginId);
             if (entry.state == PluginState.DISABLED || entry.state == PluginState.FAILED) {
@@ -78,11 +92,12 @@
     }
 
     /**
-     * 停用，撤销该插件的全部注册。
+     * 停用并保存到 settings.yaml，撤销该插件的全部注册。
      *
      * @throws IllegalArgumentException 没有这个插件
      */
     public PluginStatus disable(String pluginId) {
+        settings.writePluginEnabled(pluginId, false);
         synchronized (lock) {
             Entry entry = entry(pluginId);
             deactivate(entry);
@@ -92,6 +107,32 @@
         }
         reconcile();
         return status(pluginId);
+    }
+
+    /** 重新读取 settings.yaml：按停用列表启停插件，对配置发生变化的插件重新应用。 */
+    public void reloadSettings() {
+        Settings current = readSettings();
+        synchronized (lock) {
+            for (Entry entry : entries.values()) {
+                String id = entry.plugin.id();
+                boolean disabled = current.disabledPlugins().contains(id);
+                boolean configChanged = !Objects.equals(current.plugin(id), entry.appliedConfig);
+                if (disabled && entry.state != PluginState.DISABLED) {
+                    deactivate(entry);
+                    entry.state = PluginState.DISABLED;
+                    announce(entry);
+                } else if (!disabled && entry.state == PluginState.DISABLED) {
+                    entry.state = PluginState.WAITING;
+                    announce(entry);
+                } else if (configChanged && (entry.state == PluginState.ACTIVE || entry.state == PluginState.FAILED)) {
+                    deactivate(entry);
+                    entry.state = PluginState.WAITING;
+                    entry.error = null;
+                    announce(entry);
+                }
+            }
+        }
+        reconcile();
     }
 
     /** 全部插件，按安装顺序排列。 */
@@ -158,8 +199,11 @@
 
     private void activate(Entry entry) {
         String id = entry.plugin.id();
+        Map<String, Object> config = readSettings().plugin(id);
         PluginScope scope = new PluginScope(id);
-        ScopedPluginContext context = new ScopedPluginContext(entry.plugin, scope, extensions, services, events);
+        ScopedPluginContext context = new ScopedPluginContext(entry.plugin, scope, extensions, services, events,
+            new MapPluginConfig(id, config, credentials, System::getenv), dataRoot.resolve(id));
+        entry.appliedConfig = config;
         try {
             entry.plugin.apply(context);
             entry.scope = scope;
@@ -202,6 +246,15 @@
         return dependent.plugin.requires().stream().anyMatch(t -> provided.contains(t) && services.providerCount(t) <= 1);
     }
 
+    private Settings readSettings() {
+        try {
+            return settings.read();
+        } catch (RuntimeException e) {
+            LOG.log(Level.WARNING, "读取 settings.yaml 失败，按空配置处理：" + e.getMessage());
+            return Settings.EMPTY;
+        }
+    }
+
     private Entry entry(String pluginId) {
         Entry entry = entries.get(pluginId);
         if (entry == null) {
@@ -221,6 +274,7 @@
         String error;
         PluginScope scope;
         ScopedPluginContext context;
+        Map<String, Object> appliedConfig;
 
         Entry(Plugin plugin) {
             this.plugin = plugin;
```

变化有四处：

1. **安装时读停用列表**：在 `settings.yaml` 的 `disabledPlugins` 里的插件，直接进入 `DISABLED`。
2. **`enable` / `disable` 写回文件**：用户的选择重启后依然有效。
3. **`activate` 时记下 `appliedConfig`**：这次应用用的是哪份配置。
4. **新增 `reloadSettings()`**：对每个插件，比较当前配置和 `appliedConfig`，有变化就停用再等待重新应用（`Objects.equals` 比较两个 Map 的内容）。同时处理停用列表的变化。`FAILED` 的插件配置变了也重新尝试：用户很可能就是为了修复错误才改的配置。

`readSettings()` 读取失败（用户把 YAML 写坏了）时按空配置处理并记录警告，而不是让整个应用起不来。

#### `ProviderModelCatalog`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/llm/ProviderModelCatalog.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/llm/ProviderModelCatalog.java
@@ -7,6 +7,7 @@
 import com.pubbge.liharness.llm.ModelInfo;
 import com.pubbge.liharness.llm.ModelProvider;
 import com.pubbge.liharness.llm.ResolvedModel;
+import com.pubbge.liharness.runtime.config.SettingsFile;
 import java.util.Comparator;
 import java.util.List;
 import java.util.Optional;
@@ -18,9 +19,11 @@
     static final String FALLBACK_PROVIDER = "mock";
 
     private final Extensions<ModelProvider> providers;
+    private final SettingsFile settings;
 
-    public ProviderModelCatalog(Extensions<ModelProvider> providers) {
+    public ProviderModelCatalog(Extensions<ModelProvider> providers, SettingsFile settings) {
         this.providers = providers;
+        this.settings = settings;
     }
 
     @Override
@@ -30,12 +33,21 @@
 
     @Override
     public ModelId defaultModel() {
+        Optional<ModelId> configured = configured().filter(id -> problemWith(id).isEmpty());
+        if (configured.isPresent()) {
+            return configured.get();
+        }
         return providers.all().stream()
             .filter(p -> p.unavailableReason().isEmpty() && !p.models().isEmpty())
             .sorted(Comparator.comparing(p -> p.name().equals(FALLBACK_PROVIDER)))
             .findFirst()
             .map(p -> new ModelId(p.name(), p.models().get(0).name()))
-            .orElseThrow(() -> new ConfigurationException("没有可用的模型"));
+            .orElseThrow(() -> new ConfigurationException("没有可用的模型，请在设置中添加模型服务商"));
+    }
+
+    @Override
+    public Optional<String> configurationProblem() {
+        return configured().flatMap(this::problemWith);
     }
 
     @Override
@@ -46,6 +58,18 @@
         ModelProvider provider = providers.find(id.provider()).orElseThrow();
         ModelInfo info = provider.models().stream().filter(m -> m.name().equals(id.model())).findFirst().orElseThrow();
         return new ResolvedModel(id, info, provider.open(id.model()));
+    }
+
+    private Optional<ModelId> configured() {
+        String text = settings.read().defaultModel();
+        if (text == null) {
+            return Optional.empty();
+        }
+        try {
+            return Optional.of(ModelId.parse(text));
+        } catch (IllegalArgumentException e) {
+            throw new ConfigurationException("settings.yaml 中的 defaultModel 写法不对：" + e.getMessage());
+        }
     }
 
     private Optional<String> problemWith(ModelId id) {
```

`defaultModel()` 先看配置的默认模型，配置的不可用时才自动选择。`configurationProblem()` 只报告"配置了但不可用"的情况；没配置时自动选择，不算问题。

#### `Harness`

```diff
--- a/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
+++ b/backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
@@ -1,27 +1,35 @@
 package com.pubbge.liharness.runtime;
 
+import com.pubbge.liharness.kernel.Credentials;
 import com.pubbge.liharness.kernel.Extension;
 import com.pubbge.liharness.kernel.ExtensionPoint;
 import com.pubbge.liharness.kernel.ExtensionPoints;
 import com.pubbge.liharness.kernel.Extensions;
 import com.pubbge.liharness.kernel.Plugin;
 import com.pubbge.liharness.llm.ModelCatalog;
+import com.pubbge.liharness.runtime.config.CredentialsFile;
+import com.pubbge.liharness.runtime.config.SettingsFile;
 import com.pubbge.liharness.runtime.kernel.EventBus;
 import com.pubbge.liharness.runtime.kernel.ExtensionRegistry;
 import com.pubbge.liharness.runtime.kernel.PluginHost;
 import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
 import com.pubbge.liharness.runtime.llm.ProviderModelCatalog;
+import java.nio.file.Path;
 import java.util.ArrayList;
 import java.util.List;
+import java.util.Objects;
 import java.util.Optional;
 
 /**
  * 一个运行中的 LiHarness 实例：内核、内核服务和已安装的插件。
  *
- * <p>启动时先把内核服务（{@link ModelCatalog}）注册到服务表，再按顺序安装插件。外层（如 HTTP 服务）只通过这个类访问内核。
+ * <p>启动时先把内核服务（{@link Credentials}、{@link ModelCatalog}）注册到服务表，再按顺序安装插件。
+ * 外层（如 HTTP 服务）只通过这个类访问内核。
  */
 public final class Harness implements AutoCloseable {
 
+    private final SettingsFile settings;
+    private final CredentialsFile credentials;
     private final EventBus events;
     private final ExtensionRegistry extensions;
     private final ServiceRegistry services;
@@ -29,18 +37,30 @@
     private final ModelCatalog models;
 
     private Harness(Builder builder) {
+        this.settings = new SettingsFile(builder.home.resolve("settings.yaml"));
+        this.credentials = new CredentialsFile(builder.home.resolve(".credentials.yaml"));
         this.events = new EventBus();
         this.extensions = new ExtensionRegistry();
         this.services = new ServiceRegistry(events);
-        this.models = new ProviderModelCatalog(extensions.extensions(ExtensionPoints.MODEL_PROVIDER));
-        this.plugins = new PluginHost(extensions, services, events);
+        this.models = new ProviderModelCatalog(extensions.extensions(ExtensionPoints.MODEL_PROVIDER), settings);
+        this.plugins = new PluginHost(extensions, services, events, settings, credentials,
+            builder.home.resolve("plugins"));
 
+        services.provide(Credentials.class, credentials);
         services.provide(ModelCatalog.class, models);
         builder.plugins.forEach(plugins::install);
     }
 
     public static Builder builder() {
         return new Builder();
+    }
+
+    public SettingsFile settings() {
+        return settings;
+    }
+
+    public CredentialsFile credentials() {
+        return credentials;
     }
 
     public PluginHost plugins() {
@@ -73,9 +93,16 @@
 
     public static final class Builder {
 
+        private Path home;
         private final List<Plugin> plugins = new ArrayList<>();
 
         private Builder() {
+        }
+
+        /** 配置与数据目录，通常是 {@code ~/.liharness}。 */
+        public Builder home(Path home) {
+            this.home = home;
+            return this;
         }
 
         /** 按给定顺序安装。 */
@@ -85,6 +112,7 @@
         }
 
         public Harness start() {
+            Objects.requireNonNull(home, "home");
             return new Harness(this);
         }
     }
```

`Credentials` 作为内核服务注册，插件可以依赖它。

### 5. `plugins/openai`：从配置读服务商

#### `OpenAiSettings`

只改了注释：

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiSettings.java
package com.pubbge.liharness.plugins.openai;

import java.util.List;

/**
 * openai 插件的配置，对应 settings.yaml 中的 {@code plugins.openai}。API Key 不在这里，保存在凭据文件的
 * {@code openai.<服务商 id>} 下，或者由 {@link Provider#apiKeyEnv()} 指定的环境变量提供。
 *
 * @param reasoningEffort 推理强度：minimal、low、medium、high；为空时请求里不带这个字段
 */
public record OpenAiSettings(String reasoningEffort, List<Provider> providers) {

    /** 首次启动、还没有任何配置时提供的服务商，填上 Key 就能用。 */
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

#### `OpenAiPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiPlugin.java
package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.kernel.Credentials;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;

/**
 * 为配置中的每个服务商登记一个 {@link OpenAiCompatibleProvider}。
 * DeepSeek、通义、Kimi、GLM、Ollama 等兼容 OpenAI Chat Completions 接口的服务都走这里。
 *
 * <p>还没有任何配置时使用 {@link OpenAiSettings#PRESET}。
 */
public final class OpenAiPlugin implements Plugin {

    public static final String ID = "openai";

    /** 凭据文件中服务商 API Key 的键。 */
    public static String credentialKey(String providerId) {
        return ID + "." + providerId;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "接入兼容 OpenAI Chat Completions 接口的模型服务";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Credentials.class);
    }

    @Override
    public void apply(PluginContext context) {
        OpenAiSettings settings = context.config().isEmpty() ? OpenAiSettings.PRESET : context.config().bind(OpenAiSettings.class);
        Credentials credentials = context.service(Credentials.class);
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        IdleWatch idleWatch = new IdleWatch();
        context.onDispose(idleWatch::close);
        for (OpenAiSettings.Provider provider : settings.providers()) {
            context.register(ExtensionPoints.MODEL_PROVIDER, new OpenAiCompatibleProvider(provider,
                settings.reasoningEffort(), credentials, System::getenv, http, idleWatch));
        }
    }
}
```

- **配置为空时用 `PRESET`**：第一次启动什么都没配置，设置页里也能看到一个 DeepSeek，填上 Key 就能用。
- `requires()` 声明 `Credentials`，取出来传给服务商。
- `credentialKey()` 是公开的静态方法：设置页的接口保存 Key 时要用同一个键名。

#### `OpenAiCompatibleProvider`

API Key 先找凭据文件，再找环境变量；推理强度传给模型：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiCompatibleProvider.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiCompatibleProvider.java
@@ -1,6 +1,7 @@
 package com.pubbge.liharness.plugins.openai;
 
 import com.pubbge.liharness.kernel.ConfigurationException;
+import com.pubbge.liharness.kernel.Credentials;
 import com.pubbge.liharness.llm.ChatModel;
 import com.pubbge.liharness.llm.ModelInfo;
 import com.pubbge.liharness.llm.ModelProvider;
@@ -10,20 +11,24 @@
 import java.util.Optional;
 import java.util.function.Function;
 
-/** 一个兼容 OpenAI 接口的服务商。API Key 每次 {@link #open} 时从环境变量现取。 */
+/** 一个兼容 OpenAI 接口的服务商。API Key 每次 {@link #open} 时现取，用户更新 Key 后无需重新加载插件。 */
 final class OpenAiCompatibleProvider implements ModelProvider {
 
     static final int CONTEXT_WINDOW = 128_000;
     static final int MAX_OUTPUT_TOKENS = 8_192;
 
     private final OpenAiSettings.Provider settings;
+    private final String reasoningEffort;
+    private final Credentials credentials;
     private final Function<String, String> environment;
     private final HttpClient http;
     private final IdleWatch idleWatch;
 
-    OpenAiCompatibleProvider(OpenAiSettings.Provider settings, Function<String, String> environment, HttpClient http,
-            IdleWatch idleWatch) {
+    OpenAiCompatibleProvider(OpenAiSettings.Provider settings, String reasoningEffort, Credentials credentials,
+            Function<String, String> environment, HttpClient http, IdleWatch idleWatch) {
         this.settings = settings;
+        this.reasoningEffort = reasoningEffort;
+        this.credentials = credentials;
         this.environment = environment;
         this.http = http;
         this.idleWatch = idleWatch;
@@ -70,13 +75,14 @@
         if (!settings.models().contains(model)) {
             throw new ConfigurationException(displayName() + " 下没有模型 " + model);
         }
-        return new OpenAiChatModel(http, endpoint(), apiKey().orElse(null), model, idleWatch);
+        return new OpenAiChatModel(http, endpoint(), apiKey().orElse(null), model, reasoningEffort, idleWatch);
     }
 
-    /** API Key：从 apiKeyEnv 指定的环境变量读取。 */
+    /** API Key：先找凭据文件，再找环境变量。 */
     Optional<String> apiKey() {
-        if (settings.apiKeyEnv() == null) {
-            return Optional.empty();
+        Optional<String> saved = credentials.find(OpenAiPlugin.credentialKey(settings.id()));
+        if (saved.isPresent() || settings.apiKeyEnv() == null) {
+            return saved;
         }
         return Optional.ofNullable(environment.apply(settings.apiKeyEnv())).filter(key -> !key.isBlank());
     }
```

#### `OpenAiChatModel` 与 `OpenAiRequests`

推理强度一路传到请求体，为 null 时不带这个字段（不是所有服务都认识它）：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiChatModel.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiChatModel.java
@@ -33,13 +33,16 @@
     private final URI endpoint;
     private final String apiKey;
     private final String model;
+    private final String reasoningEffort;
     private final IdleWatch idleWatch;
 
-    OpenAiChatModel(HttpClient http, URI endpoint, String apiKey, String model, IdleWatch idleWatch) {
+    OpenAiChatModel(HttpClient http, URI endpoint, String apiKey, String model, String reasoningEffort,
+            IdleWatch idleWatch) {
         this.http = http;
         this.endpoint = endpoint;
         this.apiKey = apiKey;
         this.model = model;
+        this.reasoningEffort = reasoningEffort;
         this.idleWatch = idleWatch;
     }
 
@@ -49,7 +52,7 @@
             .timeout(RESPONSE_TIMEOUT)
             .header("Content-Type", "application/json")
             .header("Accept", "text/event-stream")
-            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(model, request)));
+            .POST(HttpRequest.BodyPublishers.ofString(OpenAiRequests.body(model, request, reasoningEffort)));
         if (apiKey != null) {
             builder.header("Authorization", "Bearer " + apiKey);
         }
```

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiRequests.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiRequests.java
@@ -14,12 +14,15 @@
     private OpenAiRequests() {
     }
 
-    static String body(String model, ChatRequest request) {
+    static String body(String model, ChatRequest request, String reasoningEffort) {
         ObjectNode body = MAPPER.createObjectNode();
         body.put("model", model);
         body.put("stream", true);
         body.putObject("stream_options").put("include_usage", true);
         body.put("max_tokens", request.maxOutputTokens());
+        if (reasoningEffort != null) {
+            body.put("reasoning_effort", reasoningEffort);
+        }
         ArrayNode messages = body.putArray("messages");
         if (!request.systemPrompt().isEmpty()) {
             messages.addObject().put("role", "system").put("content", request.systemPrompt());
```

### 6. `server`

`HarnessConfiguration`：把数据目录传给 `Harness`。

```diff
--- a/backend/liharness-server/src/main/java/com/pubbge/liharness/server/HarnessConfiguration.java
+++ b/backend/liharness-server/src/main/java/com/pubbge/liharness/server/HarnessConfiguration.java
@@ -14,8 +14,9 @@
 class HarnessConfiguration {
 
     @Bean(destroyMethod = "close")
-    Harness harness() {
+    Harness harness(ServerProperties properties) {
         return Harness.builder()
+            .home(properties.dataDir())
             .plugins(BuiltinPlugins.all())
             .start();
     }
```

#### `PluginConfigEditor`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/PluginConfigEditor.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.runtime.Harness;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/** 修改某个插件在 settings.yaml 中的配置节，然后让插件宿主重新应用发生变化的插件。 */
@Component
class PluginConfigEditor {

    private final Harness harness;

    PluginConfigEditor(Harness harness) {
        this.harness = harness;
    }

    Map<String, Object> read(String pluginId) {
        return new LinkedHashMap<>(harness.settings().read().plugin(pluginId));
    }

    synchronized void update(String pluginId, Consumer<Map<String, Object>> change) {
        Map<String, Object> config = read(pluginId);
        change.accept(config);
        harness.settings().writePluginConfig(pluginId, config);
        harness.plugins().reloadSettings();
    }
}
```

"修改某个插件的配置"的统一入口：读出当前配置 → 修改 → 写回 → 让插件宿主重新加载。`synchronized` 保证两个修改请求不会交错。

#### `ModelController`

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ModelController.java
package com.pubbge.liharness.server.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
import com.pubbge.liharness.plugins.openai.OpenAiSettings;
import com.pubbge.liharness.runtime.Harness;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模型设置：服务商的增删改、当前模型、推理强度、测试连接。服务商配置保存在 {@code plugins.openai}，
 * API Key 保存在凭据文件中，任何接口都不会返回 Key 本身。每个修改接口都返回最新的 {@link Overview}。
 */
@RestController
@RequestMapping("/api/models")
class ModelController {

    private static final Set<String> EFFORTS = Set.of("minimal", "low", "medium", "high");

    private final Harness harness;
    private final PluginConfigEditor editor;
    private final ObjectMapper mapper;

    ModelController(Harness harness, PluginConfigEditor editor, ObjectMapper mapper) {
        this.harness = harness;
        this.editor = editor;
        this.mapper = mapper;
    }

    @GetMapping
    Overview overview() {
        OpenAiSettings settings = openAi();
        String current = null;
        String label = null;
        try {
            ModelId id = harness.models().defaultModel();
            current = id.toString();
            label = harness.models().providers().stream().filter(p -> p.name().equals(id.provider())).findFirst()
                .map(p -> p.displayName() + " · " + id.model()).orElse(current);
        } catch (RuntimeException e) {
            // 没有任何可用模型，current 留空，problem 中说明原因
        }
        List<ProviderView> providers = new ArrayList<>();
        for (OpenAiSettings.Provider p : settings.providers()) {
            providers.add(new ProviderView(p.id(), p.displayName(), p.baseUrl(), p.endpointPath(), p.models(),
                keySource(p), p.keyRequired(), true));
        }
        harness.models().providers().stream().filter(p -> settings.providers().stream().noneMatch(s -> s.id().equals(p.name())))
            .forEach(p -> providers.add(new ProviderView(p.name(), p.displayName(), null, null,
                p.models().stream().map(ModelInfo::name).toList(), "NOT_REQUIRED", false, false)));
        String problem = harness.models().configurationProblem().orElse(current == null ? "没有可用的模型" : null);
        return new Overview(current, label, problem, providers, settings.reasoningEffort(),
            harness.settings().path().toString(), harness.credentials().path().toString());
    }

    @PutMapping("/current")
    Overview select(@RequestBody Selection request) {
        ModelId id = ModelId.parse(request.model());
        ModelProvider provider = harness.models().providers().stream().filter(p -> p.name().equals(id.provider())).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("没有名为 " + id.provider() + " 的服务商"));
        if (provider.models().stream().noneMatch(m -> m.name().equals(id.model()))) {
            throw new IllegalArgumentException(provider.displayName() + " 下没有模型 " + id.model());
        }
        harness.settings().writeDefaultModel(id.toString());
        return overview();
    }

    @PutMapping("/reasoning-effort")
    Overview reasoningEffort(@RequestBody Effort request) {
        String effort = request.effort() == null || request.effort().isBlank() ? null : request.effort().strip();
        if (effort != null && !EFFORTS.contains(effort)) {
            throw new BadRequestException("推理强度只能是 minimal、low、medium、high 或留空");
        }
        editor.update(OpenAiPlugin.ID, config -> {
            ensureProviders(config);
            if (effort == null) {
                config.remove("reasoningEffort");
            } else {
                config.put("reasoningEffort", effort);
            }
        });
        return overview();
    }

    /** 添加或修改服务商。apiKey 为空表示不修改已保存的 Key。 */
    @PutMapping("/providers/{id}")
    Overview saveProvider(@PathVariable String id, @RequestBody ProviderForm form) {
        if (!id.matches("[A-Za-z0-9_-]+")) {
            throw new BadRequestException("服务商 id 只能包含字母、数字、短横线和下划线");
        }
        if (form.baseUrl() == null || form.baseUrl().isBlank()) {
            throw new BadRequestException("请填写接口地址");
        }
        List<String> models = form.models() == null ? List.of()
            : form.models().stream().map(String::strip).filter(m -> !m.isEmpty()).distinct().toList();
        if (models.isEmpty()) {
            throw new BadRequestException("至少填写一个模型");
        }
        if (harness.models().providers().stream().anyMatch(p -> p.name().equals(id))
                && openAi().providers().stream().noneMatch(p -> p.id().equals(id))) {
            throw new BadRequestException("服务商 " + id + " 是内置的，不能修改");
        }
        if (form.apiKey() != null && !form.apiKey().isBlank()) {
            harness.credentials().save(OpenAiPlugin.credentialKey(id), form.apiKey().strip());
        }
        OpenAiSettings.Provider existing = openAi().providers().stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
        OpenAiSettings.Provider provider = new OpenAiSettings.Provider(id,
            form.name() == null || form.name().isBlank() ? id : form.name().strip(), form.baseUrl().strip(),
            form.endpoint() == null || form.endpoint().isBlank() ? null : form.endpoint().strip(),
            form.requiresKey(), existing == null ? null : existing.apiKeyEnv(), models);
        writeProviders(list -> {
            int index = list.indexOf(existing);
            if (index >= 0) {
                list.set(index, provider);
            } else {
                list.add(provider);
            }
        });
        if (harness.settings().read().defaultModel() == null) {
            harness.models().providers().stream().filter(p -> p.name().equals(id) && p.unavailableReason().isEmpty())
                .findFirst().ifPresent(p -> harness.settings().writeDefaultModel(id + "/" + models.get(0)));
        }
        return overview();
    }

    @DeleteMapping("/providers/{id}")
    Overview deleteProvider(@PathVariable String id) {
        writeProviders(list -> list.removeIf(p -> p.id().equals(id)));
        harness.credentials().remove(OpenAiPlugin.credentialKey(id));
        String current = harness.settings().read().defaultModel();
        if (current != null && current.startsWith(id + "/")) {
            harness.settings().writeDefaultModel(null);
        }
        return overview();
    }

    /** 发一条很短的请求，确认地址、Key 和模型名都对。不传 model 时测试当前模型。 */
    @PostMapping("/test")
    TestResult test(@RequestBody(required = false) Selection request) {
        ModelId id = request == null || request.model() == null ? harness.models().defaultModel() : ModelId.parse(request.model());
        ResolvedModel model = harness.models().resolve(id);
        long start = System.nanoTime();
        String reply = model.model().stream(new ChatRequest("", List.of(Message.user("ping")), 16),
            CancellationToken.NONE).collect(chunk -> { }).text();
        long millis = (System.nanoTime() - start) / 1_000_000;
        return new TestResult(true, "连接成功，用时 " + millis + " 毫秒" + (reply.isBlank() ? "" : "，模型回复：" + abbreviate(reply)), millis);
    }

    private OpenAiSettings openAi() {
        Map<String, Object> config = editor.read(OpenAiPlugin.ID);
        return config.isEmpty() ? OpenAiSettings.PRESET : mapper.convertValue(config, OpenAiSettings.class);
    }

    private void writeProviders(Consumer<List<OpenAiSettings.Provider>> change) {
        List<OpenAiSettings.Provider> providers = new ArrayList<>(openAi().providers());
        change.accept(providers);
        editor.update(OpenAiPlugin.ID, config -> config.put("providers", providers.stream().map(this::toMap).toList()));
    }

    /** 配置节为空时插件使用预置服务商；写入其他字段前先把预置服务商写进去，避免它们消失。 */
    private void ensureProviders(Map<String, Object> config) {
        if (!config.containsKey("providers")) {
            config.put("providers", OpenAiSettings.PRESET.providers().stream().map(this::toMap).toList());
        }
    }

    /** 转成写入 settings.yaml 的 Map，去掉为空的字段，让文件保持简洁。 */
    private Map<String, Object> toMap(OpenAiSettings.Provider provider) {
        Map<String, Object> map = new LinkedHashMap<>();
        Map<?, ?> fields = mapper.convertValue(provider, Map.class);
        fields.forEach((key, value) -> {
            if (value != null) {
                map.put(String.valueOf(key), value);
            }
        });
        return map;
    }

    private String keySource(OpenAiSettings.Provider provider) {
        if (harness.credentials().find(OpenAiPlugin.credentialKey(provider.id())).isPresent()) {
            return "SAVED";
        }
        if (provider.apiKeyEnv() != null && Optional.ofNullable(System.getenv(provider.apiKeyEnv())).filter(k -> !k.isBlank()).isPresent()) {
            return "ENV";
        }
        return provider.keyRequired() ? "MISSING" : "NOT_REQUIRED";
    }

    private static String abbreviate(String text) {
        String line = text.strip();
        return line.length() > 40 ? line.substring(0, 40) + "…" : line;
    }

    /**
     * @param currentModel    当前使用的 {@code 服务商/模型}
     * @param problem         配置的默认模型不能用的原因，可以用时为 null
     * @param reasoningEffort 推理强度，为 null 表示不在请求中携带
     */
    record Overview(String currentModel, String currentLabel, String problem, List<ProviderView> providers,
            String reasoningEffort, String settingsFile, String credentialsFile) {
    }

    /**
     * @param keySource SAVED、ENV、NOT_REQUIRED、MISSING 之一
     * @param editable  内置服务商（如 Mock）不能在界面上修改
     */
    record ProviderView(String id, String name, String baseUrl, String endpoint, List<String> models, String keySource,
            boolean requiresKey, boolean editable) {
    }

    record ProviderForm(String name, String baseUrl, String endpoint, List<String> models, String apiKey,
            Boolean requiresKey) {
    }

    record Selection(String model) {
    }

    record Effort(String effort) {
    }

    record TestResult(boolean ok, String message, long latencyMs) {
    }
}
```

设置页需要的全部接口：

| 接口 | 作用 |
|---|---|
| `GET /api/models` | 概览：当前模型、所有服务商、Key 的状态、配置文件路径 |
| `PUT /api/models/current` | 切换当前模型，写入 `defaultModel` |
| `PUT /api/models/reasoning-effort` | 设置推理强度 |
| `PUT /api/models/providers/{id}` | 添加或修改服务商 |
| `DELETE /api/models/providers/{id}` | 删除服务商，连同它的 Key |
| `POST /api/models/test` | 发一条很短的请求测试连接 |

几个值得注意的地方：

- **任何接口都不返回 Key 本身**，只返回 `keySource`：`SAVED`（凭据文件里有）、`ENV`（来自环境变量）、`NOT_REQUIRED`、`MISSING`。Key 一旦保存，界面上只能覆盖，不能查看。
- **修改接口都返回最新的概览**，前端不用再请求一次。
- **`ensureProviders`**：配置节为空时插件用 `PRESET`。如果用户第一次操作是"设置推理强度"，直接写入会产生一个只有 `reasoningEffort`、没有 `providers` 的配置节，预置的 DeepSeek 就消失了。所以写入其他字段前先把预置服务商写进去。
- **`toMap` 去掉值为 null 的字段**，让 `settings.yaml` 保持简洁。
- 保存服务商时如果还没有默认模型，自动选这个服务商的第一个模型。
- 内置服务商（Mock）不在 `plugins.openai` 里，不能修改。
- **测试连接用 `CancellationToken.NONE`**，`max_tokens` 只给 16：只是确认能通，不需要长回答。

## 前端改动

本章前端改动较多，以下文件**直接从参考答案复制**（`dev-testing-1203` 分支上的同名文件），最终版里它们不会再变。在仓库根目录执行：

```bash
git checkout dev-testing-1203 -- desktop/src/api/models.ts desktop/src/api/modelForm.ts desktop/src/api/modelForm.test.ts \
  desktop/src/components/ModelPicker.tsx desktop/src/components/EffortPicker.tsx desktop/src/components/usePopover.ts \
  desktop/src/components/ComingSoon.tsx desktop/src/features.ts desktop/src/settings
```


| 文件 | 作用 |
|---|---|
| `api/models.ts` | 模型设置相关的类型和接口调用 |
| `api/modelForm.ts`、`api/modelForm.test.ts` | 添加服务商表单的辅助函数及其测试 |
| `components/ModelPicker.tsx` | 输入框旁边的模型选择器，按服务商分组 |
| `components/EffortPicker.tsx` | 推理强度选择器 |
| `components/usePopover.ts` | 弹出菜单的开关和点击外部关闭 |
| `components/ComingSoon.tsx`、`features.ts` | 还没实现的栏目的占位 |
| `settings/SettingsPage.tsx` | 设置页框架：左边栏目，右边内容 |
| `settings/ModelSettings.tsx` | "模型"栏目：服务商卡片、添加 / 编辑表单 |

下面三个文件是本章的版本：

`desktop/src/App.tsx`：读取模型概览，管理设置页的开关。

```tsx
// desktop/src/App.tsx
import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import type { BackendStatus } from "./api/types";
import { getModels, selectModel, type ModelsOverview } from "./api/models";
import { Chat } from "./Chat";
import { Logo } from "./components/Icon";
import { SettingsPage } from "./settings/SettingsPage";
import "./App.css";

export default function App() {
  const [status, setStatus] = useState<BackendStatus>({ state: "starting" });
  // 模型设置：输入框的模型选择器和设置页共用一份，任何一边改了另一边马上看到
  const [models, setModels] = useState<ModelsOverview>();
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [modelError, setModelError] = useState<string>();
  const ready = status.state === "ready";

  // 后端就绪后读一次；窗口重新获得焦点时再读一次（你可能刚用编辑器改过 settings.yaml）
  useEffect(() => {
    if (!ready) return;
    const load = () => {
      getModels().then(setModels).catch((e) => setModelError(String(e)));
    };
    load();
    window.addEventListener("focus", load);
    return () => window.removeEventListener("focus", load);
  }, [ready]);

  async function choose(model: string) {
    try {
      setModels(await selectModel(model));
      setModelError(undefined);
    } catch (e) {
      setModelError(e instanceof Error ? e.message : String(e));
    }
  }

  useEffect(() => {
    // disposed：组件是否已经卸载。开发模式下 React 的 StrictMode 会故意把 effect 执行两遍
    let disposed = false;
    let unlisten: UnlistenFn | undefined;
    (async () => {
      // 先订阅后端状态事件，再主动查一次当前状态，才不会错过“启动完成”的那一刻
      const off = await listen<BackendStatus>("backend://status", (e) => setStatus(e.payload));
      if (disposed) {
        off();
        return;
      }
      unlisten = off;
      const current = await invoke<BackendStatus>("backend_status");
      if (!disposed) setStatus(current);
    })();
    return () => {
      disposed = true;
      unlisten?.();
    };
  }, []);

  if (!ready) return <Splash status={status} />;

  if (settingsOpen) {
    return <SettingsPage models={models} status={status} onModelsChange={setModels} onClose={() => setSettingsOpen(false)} />;
  }

  return (
    <div className="app">
      <Chat
        models={models}
        modelError={modelError}
        onModelsChange={setModels}
        onSelectModel={(m) => void choose(m)}
        onOpenSettings={() => setSettingsOpen(true)}
      />
    </div>
  );
}

/** 后端还没就绪时占满窗口的启动画面。界面上从不显示令牌 */
function Splash({ status }: { status: BackendStatus }) {
  return (
    <div className="splash">
      <Logo size={56} />
      <h1>LiHarness</h1>
      {status.state === "starting" && (
        <p>
          <span className="spinner" /> 正在启动后端…
        </p>
      )}
      {status.state === "failed" && <p className="splash-error">后端启动失败：{status.error}</p>}
      {status.state === "stopped" && <p>后端已停止</p>}
    </div>
  );
}
```

`desktop/src/components/Composer.tsx`：加上推理强度和模型选择器。

```tsx
// desktop/src/components/Composer.tsx
import { useEffect, useRef, useState } from "react";
import type { ModelsOverview } from "../api/models";
import { EffortPicker } from "./EffortPicker";
import { Icon } from "./Icon";
import { ModelPicker } from "./ModelPicker";

/**
 * 底部输入框。上面是多行文本框（Enter 发送，Shift+Enter 换行）；
 * 下面一排：推理强度、模型选择、发送 / 停止。
 */
export function Composer({
  busy,
  models,
  onSend,
  onStop,
  onModelsChange,
  onSelectModel,
  onOpenSettings,
}: {
  busy: boolean;
  models: ModelsOverview | undefined;
  onSend: (text: string) => void;
  onStop?: () => void;
  onModelsChange: (o: ModelsOverview) => void;
  onSelectModel: (model: string) => void;
  onOpenSettings: () => void;
}) {
  const [text, setText] = useState("");
  const ref = useRef<HTMLTextAreaElement>(null);

  // 高度跟着内容变，最多 8 行左右
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    el.style.height = "auto";
    el.style.height = Math.min(el.scrollHeight, 200) + "px";
  }, [text]);

  function submit() {
    const t = text.trim();
    if (!t || busy) return;
    setText("");
    onSend(t);
  }

  return (
    <div className="composer">
      <textarea
        ref={ref}
        rows={1}
        value={text}
        placeholder="给 LiHarness 发送消息（Enter 发送，Shift+Enter 换行）"
        autoFocus
        onChange={(e) => setText(e.target.value)}
        onKeyDown={(e) => {
          // isComposing：中文输入法正在选字时按的 Enter 不算发送
          if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) {
            e.preventDefault();
            submit();
          }
        }}
      />
      <div className="composer-bar">
        <div className="grow" />
        <EffortPicker overview={models} onChange={onModelsChange} />
        <ModelPicker overview={models} onSelect={onSelectModel} onOpenSettings={onOpenSettings} />
        {busy ? (
          <button type="button" className="send-btn stop" onClick={onStop} disabled={!onStop} title="停止">
            <Icon name="stop" size={14} />
          </button>
        ) : (
          <button type="button" className="send-btn" onClick={submit} disabled={!text.trim()} title="发送">
            <Icon name="arrowUp" size={17} />
          </button>
        )}
      </div>
    </div>
  );
}
```

`desktop/src/Chat.tsx`：顶栏加设置按钮；欢迎页显示当前模式；默认模型不可用时在输入框上方提示原因。

```tsx
// desktop/src/Chat.tsx
import { useEffect, useRef, useState } from "react";
import { cancelTurn, chat } from "./api/client";
import type { ModelsOverview } from "./api/models";
import type { ChatEvent, ChatLine, TokenUsage } from "./api/types";
import { Composer } from "./components/Composer";
import { Icon, Logo } from "./components/Icon";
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
export function Chat({
  models,
  modelError,
  onModelsChange,
  onSelectModel,
  onOpenSettings,
}: {
  models: ModelsOverview | undefined;
  modelError: string | undefined;
  onModelsChange: (o: ModelsOverview) => void;
  onSelectModel: (model: string) => void;
  onOpenSettings: () => void;
}) {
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
        <button type="button" className="icon-btn" title="设置" onClick={onOpenSettings}>
          <Icon name="gear" size={16} />
        </button>
      </header>

      <div className="main-scroll">
        {items.length === 0 ? (
          <div className="welcome">
            <Logo size={44} />
            <h1>和你的 Harness 说点什么</h1>
            {models?.currentModel?.startsWith("mock/") ?? true ? (
              <p>当前是 <b>Mock 演示模式</b>，不联网也不花钱。在设置里添加模型服务商即可换成真实模型。</p>
            ) : (
              <p>当前模型：{models?.currentLabel ?? models?.currentModel}</p>
            )}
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
        {(modelError || models?.problem) && <p className="composer-error">{modelError ?? models?.problem}</p>}
        <Composer
          busy={busy}
          models={models}
          onSend={(t) => void send(t)}
          onStop={runningTurn ? () => void cancelTurn(runningTurn) : undefined}
          onModelsChange={onModelsChange}
          onSelectModel={onSelectModel}
          onOpenSettings={onOpenSettings}
        />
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

### curl

```bash
rm -rf ~/.liharness-dev        # 从干净的状态开始
unset DEEPSEEK_API_KEY
./mvnw -q package -DskipTests
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev
```

```bash
# 概览：当前是 mock/echo，DeepSeek 的 keySource 是 MISSING
curl -s http://127.0.0.1:8765/api/models -H "Authorization: Bearer dev-token"

# 给 DeepSeek 填 Key
curl -s -X PUT http://127.0.0.1:8765/api/models/providers/deepseek \
  -H "Authorization: Bearer dev-token" -H "Content-Type: application/json" \
  -d '{"name":"DeepSeek","baseUrl":"https://api.deepseek.com","models":["deepseek-chat","deepseek-reasoner"],"apiKey":"sk-你的Key","requiresKey":true}'

# 测试连接
curl -s -X POST http://127.0.0.1:8765/api/models/test \
  -H "Authorization: Bearer dev-token" -H "Content-Type: application/json" -d '{}'
```

然后看看两个文件：

```bash
cat ~/.liharness-dev/settings.yaml          # plugins.openai 下有 DeepSeek，defaultModel 是 deepseek/deepseek-chat
ls -l ~/.liharness-dev/.credentials.yaml    # -rw------- 
```

停用一个插件后重启，它仍然是停用的：

```bash
curl -s -X PUT http://127.0.0.1:8765/api/plugins/mock \
  -H "Authorization: Bearer dev-token" -H "Content-Type: application/json" -d '{"enabled":false}'
grep -A1 disabledPlugins ~/.liharness-dev/settings.yaml
```

### 桌面应用

1. 不设环境变量启动。欢迎页提示"Mock 演示模式"。
2. 点右上角的齿轮进入设置 → 模型，DeepSeek 卡片显示缺少 Key。编辑，填上 Key，保存，点测试连接。
3. 返回对话，输入框旁的模型选择器里选 `deepseek-chat`，提问，回答下面显示 `deepseek/deepseek-chat`。
4. 再添加一个服务商试试，比如本地的 Ollama（地址 `http://localhost:11434/v1`，不需要 Key）。
5. 关掉应用重新打开，设置都还在。

## 常见问题

**改了 `settings.yaml` 没有生效。** 用编辑器直接改文件后，需要触发一次 `reloadSettings()`。目前只有通过设置页的接口修改才会自动触发；直接改文件可以重启应用。

**`settings.yaml` 里的注释没了。** 程序写入时会重新排版，这是已知的限制。

## 小结

插件现在有了配置，配置可以在界面上修改，修改后插件自动重新加载；密钥和普通配置分开存放。

到这里，"调用模型"这条线就完整了。但对话本身还是保存在前端：刷新页面就没了，后端也无法基于历史做任何事情（工具调用、压缩、记忆……）。→ [第 07 章](07-sessions.md)：会话事件日志。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[05 插件内核](05-plugin-kernel.md) · 下一章：[07 会话事件日志与 Agent](07-sessions.md)
<!-- nav:end -->
