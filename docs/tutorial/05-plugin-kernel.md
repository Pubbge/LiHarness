# 05 插件内核

## 本章目标

把"组装"这件事从 Spring 配置类里拿出来，交给一个**插件内核**：

- 每一种能力（DeepSeek 服务商、Mock 服务商，以及以后的工具、存储、护栏……）都是一个**插件**；
- 插件通过**扩展点**把自己的东西挂到系统上；
- 插件可以在运行时**停用和启用**，停用时它挂上去的一切自动撤销；
- 插件之间可以通过**服务**协作，依赖的服务不在时自动等待。

做完之后：界面上看起来没有变化。但用 curl 停用 `openai` 插件，下一次提问立即改用 Mock；再停用 `mock`，提问返回"没有可用的模型"；重新启用，又恢复了。

这一章是整个项目的骨架，后面每一章加的能力都是一个插件。概念比较多，建议先通读一遍"设计"再动手。

## 为什么需要插件内核

上一章结束时，组装代码是这样的：

```java
return new ProviderModelCatalog(List.of(
    new OpenAiCompatibleProvider(deepseek, System::getenv, http),
    new MockModelProvider()));
```

它有三个问题：

1. **每加一样能力都要改 server。** 后面还有十几个工具、存储、护栏、技能……全部写在 server 的配置类里，server 会变成一个什么都知道的大泥球。
2. **创建之后就不能变。** 用户在设置页改了服务商的配置，只能重启。想临时关掉某个能力也做不到。
3. **没有生命周期。** `IdleWatch` 有一个后台线程，谁负责关闭它？以后的 MCP 插件会启动外部进程，谁负责结束它们？

插件内核把这三件事统一解决：能力以插件为单位装卸，每个插件自己负责注册和清理，内核负责在正确的时机调用它们。

## 设计

### 三个核心概念

```mermaid
flowchart LR
    subgraph 插件
        P1["mock 插件"]
        P2["openai 插件"]
    end
    subgraph 内核
        EP["扩展点 MODEL_PROVIDER<br/>（可以有多个）"]
        SV["服务表<br/>（每种类型一个）"]
        EB["事件总线"]
    end
    P1 -- "register(MODEL_PROVIDER, mock)" --> EP
    P2 -- "register(MODEL_PROVIDER, deepseek)" --> EP
    MC["ModelCatalog<br/>（内核服务）"] -- "读取实时列表" --> EP
    MC -. "provide" .-> SV
```

| 概念 | 是什么 | 例子 |
|---|---|---|
| **插件** `Plugin` | 一个可以装卸的能力单元，有唯一 id | `mock`、`openai` |
| **扩展点** `ExtensionPoint<T>` | 一种"可以同时有多个实现"的插槽 | `MODEL_PROVIDER`：可以同时有 DeepSeek、Mock、Ollama…… |
| **服务** | 一种"同一时刻只有一个生效"的单例 | `ModelCatalog`；以后的会话存储 `SessionStore` |

扩展点和服务的区别是这一章最需要分清的：**可以有零到多个、并列生效的，用扩展点；必须有、且只能有一个的，用服务。** 服务还参与依赖计算（见下面），扩展点不参与。

### 插件怎么注册：`PluginContext`

插件只有一个需要实现的方法：

```java
void apply(PluginContext context) throws Exception;
```

内核调用 `apply` 时传入一个 `PluginContext`，这是插件和内核之间**唯一的通道**：

| 方法 | 作用 |
|---|---|
| `register(point, extension)` | 往扩展点加一项 |
| `extensions(point)` | 读取某个扩展点的实时列表（可以是别的插件注册的） |
| `provide(type, service)` | 提供一个服务 |
| `service(type)` | 取一个依赖的服务 |
| `on(eventType, listener)` | 订阅事件 |
| `onDispose(cleanup)` | 登记停用时要做的清理 |

### 停用时自动撤销：作用域

每次注册都返回一个 `Registration`（上一章见过：关闭即撤销）。`PluginContext` 会把每个插件的所有 `Registration` 记在这个插件的**作用域**（`PluginScope`）里。停用插件时，内核关闭它的作用域，按**注册的逆序**全部撤销。

所以插件作者**不需要写任何反注册的代码**：

```java
public void apply(PluginContext context) {
    IdleWatch idleWatch = new IdleWatch();
    context.onDispose(idleWatch::close);                 // 第 1 个注册
    context.register(MODEL_PROVIDER, new Provider(...)); // 第 2 个注册
}
// 停用时：先撤销第 2 个（服务商从扩展点消失），再执行第 1 个（关闭 IdleWatch）
```

为什么是逆序？后注册的东西可能依赖先注册的东西（这里服务商依赖 `IdleWatch`），逆序撤销保证"依赖者先走，被依赖者后走"。这和 try-with-resources 关闭多个资源的顺序是一个道理。

### 读取方看到的是实时视图

`ModelCatalog` 拿到的不是"服务商列表"，而是 `Extensions<ModelProvider>`——扩展点的**实时视图**。每次调用 `all()` 都返回当前的快照。插件启停之后，下一次调用自然就看到了变化，读取方不需要订阅任何通知。

### 服务与依赖

插件可以声明自己依赖哪些服务：

```java
default Set<Class<?>> requires() { return Set.of(); }
```

内核保证：**只有依赖的服务全部可用时，才调用 `apply`**；运行中依赖的服务消失了，这个插件会被自动停用；服务恢复后，再自动启用。

这个机制在本章还用不上（两个插件都没有依赖），但它是后面很多章节的基础。举一个[第 11 章](11-guardrails.md)的例子：执行命令的工具（`shell` 插件）必须在用户批准后才能执行危险命令，审批能力由 `guardrails` 插件以服务 `ToolApprovals` 提供。`shell` 声明依赖 `ToolApprovals`，于是：

- `guardrails` 没启动之前，`shell` 不会启动，**不会出现"命令工具已经可以用了、但审批还没就绪"的窗口期**；
- 用户停用 `guardrails`，`shell` 自动跟着停用；
- 重新启用 `guardrails`，`shell` 自动恢复。

插件的安装顺序因此**不重要**，真正的启动顺序由依赖关系决定。

### 插件的生命周期

```mermaid
stateDiagram-v2
    [*] --> WAITING: install
    WAITING --> ACTIVE: 依赖的服务都在，apply 成功
    WAITING --> FAILED: apply 抛异常（已注册的全部回滚）
    ACTIVE --> WAITING: 依赖的服务消失
    ACTIVE --> DISABLED: 用户停用
    FAILED --> WAITING: 用户重新启用
    DISABLED --> WAITING: 用户启用
```

`apply` 抛异常时，这个插件已经完成的注册全部回滚（关闭它的作用域），状态变为 `FAILED` 并记下原因，**其他插件不受影响**。一个插件写错了不会拖垮整个应用。

### 核心算法：`reconcile`

`PluginHost` 的核心是一个"调和"循环：每当服务出现或消失，就让每个插件的状态和当前可用的服务保持一致，直到不再变化。

```
重复：
    按启动的逆序，把"依赖已经不满足"的 ACTIVE 插件停掉 → WAITING
    把"依赖已经满足"的 WAITING 插件启动 → ACTIVE 或 FAILED
直到这一轮没有任何变化
```

为什么要循环？因为启动一个插件可能**提供**新的服务，让另一个等待中的插件的依赖得到满足；停用一个插件可能**撤销**服务，让别的插件失去依赖。一轮不够，要一直做到稳定为止。

**重入问题。** 插件在 `apply` 里调用 `provide`，服务表会发布"服务出现"事件，事件又会触发 `reconcile`——而我们正在 `reconcile` 里面。直接递归会把状态搞乱。所以用一个标志位：正在调和时再次请求，只标记 `dirty = true`；当前这一轮结束前检查标志，需要的话再来一轮。

### 内核服务与 `Harness`

`Harness` 是一个运行中的实例：它创建事件总线、扩展点注册表、服务表、插件宿主，把**内核服务**（现在只有 `ModelCatalog`）放进服务表，然后安装插件。外面（Spring）只通过 `Harness` 访问内核。

内核服务和插件提供的服务放在同一个服务表里，对插件来说没有区别：都用 `requires()` 声明、用 `service()` 获取。

### 为什么不用 Spring 来做这些

Spring 的容器也能管理组件和依赖，为什么要自己写？

- **运行时启停**：Spring 的 bean 在容器启动时创建，之后基本不变。我们需要在运行中停用、启用、重新加载插件。
- **作用域撤销**：Spring 没有"撤销某个组件注册过的一切"这种概念。
- **将来的外部插件**：别人写的插件 jar 要能在运行时装进来，插件作者不应该需要懂 Spring。
- **内核要能脱离 Spring 运行**：测试时直接 `Harness.builder().plugins(...).start()`，不需要启动 Spring 容器。

所以分工是：Spring 只负责 HTTP 层和进程生命周期；`Harness` 是一个普通的 Java 对象，Spring 创建它、在退出时关闭它。

### 新模块 `liharness-runtime`

插件内核的实现放在新模块 `liharness-runtime`：

```mermaid
flowchart TB
    server --> runtime["liharness-runtime<br/>插件宿主、内核服务"]
    server --> plugins
    runtime --> api
    plugins --> api
```

注意 **plugins 不依赖 runtime**。插件只能看到 api 里的接口（`Plugin`、`PluginContext`、`ExtensionPoints`……），看不到内核的实现。这条边界由 Maven 强制。

## 跟着写

### 1. Maven

父工程加入 runtime 模块：

```diff
--- a/pom.xml
+++ b/pom.xml
@@ -10,9 +10,10 @@
     <packaging>pom</packaging>
     <name>LiHarness</name>
 
-    <!-- 依赖方向：server → plugins → api。插件只能看到 api -->
+    <!-- 依赖方向：server → runtime + plugins → api。插件只能看到 api -->
     <modules>
         <module>backend/liharness-api</module>
+        <module>backend/liharness-runtime</module>
         <module>backend/liharness-plugins</module>
         <module>backend/liharness-server</module>
     </modules>
@@ -36,6 +37,11 @@
             <dependency>
                 <groupId>com.pubbge.liharness</groupId>
                 <artifactId>liharness-api</artifactId>
+                <version>${project.version}</version>
+            </dependency>
+            <dependency>
+                <groupId>com.pubbge.liharness</groupId>
+                <artifactId>liharness-runtime</artifactId>
                 <version>${project.version}</version>
             </dependency>
             <dependency>
```

`backend/liharness-runtime/pom.xml`（新文件）：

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

`backend/liharness-server/pom.xml`：依赖 runtime 和 plugins。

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

    <artifactId>liharness-server</artifactId>
    <name>LiHarness Server</name>
    <description>Spring Boot 外壳：组装内核、HTTP 与 SSE 接口、进程生命周期。</description>

    <dependencies>
        <dependency>
            <groupId>com.pubbge.liharness</groupId>
            <artifactId>liharness-runtime</artifactId>
        </dependency>
        <dependency>
            <groupId>com.pubbge.liharness</groupId>
            <artifactId>liharness-plugins</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>

    <build>
        <!-- 产物固定为 liharness-server.jar，桌面外壳按这个名字查找 -->
        <finalName>${project.artifactId}</finalName>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <executions>
                    <execution>
                        <goals>
                            <goal>repackage</goal>
                        </goals>
                    </execution>
                </executions>
            </plugin>
        </plugins>
    </build>
</project>
```

### 2. `api`：插件契约

#### `kernel/Extension`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/Extension.java
package com.pubbge.liharness.kernel;

/** 可以注册到 {@link ExtensionPoint} 的对象。名字在同一个扩展点内唯一，用于查找和在界面上展示。 */
public interface Extension {

    String name();
}
```

所有能注册到扩展点的东西都要有一个名字：同一个扩展点里不能重名，界面上也要显示它。

#### `kernel/ExtensionPoint`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoint.java
package com.pubbge.liharness.kernel;

import java.util.Objects;

/**
 * 一种可以有多个实现同时生效的扩展，例如工具、模型服务商、Agent。
 *
 * <p>扩展点按实例比较，同名的两个扩展点互不相干。内核定义的扩展点集中在 {@link ExtensionPoints}。
 *
 * @param <T> 扩展的类型
 */
public final class ExtensionPoint<T extends Extension> {

    private final String name;
    private final Class<T> type;

    private ExtensionPoint(String name, Class<T> type) {
        this.name = Objects.requireNonNull(name, "name");
        this.type = Objects.requireNonNull(type, "type");
    }

    public static <T extends Extension> ExtensionPoint<T> of(String name, Class<T> type) {
        return new ExtensionPoint<>(name, type);
    }

    public String name() {
        return name;
    }

    public Class<T> type() {
        return type;
    }

    @Override
    public String toString() {
        return "ExtensionPoint[" + name + "]";
    }
}
```

扩展点是一个**带类型的键**：`ExtensionPoint<ModelProvider>` 只能注册 `ModelProvider`，读出来的也是 `ModelProvider`，编译器帮你检查。这叫"类型安全的异构容器"模式（《Effective Java》第 33 条）：注册表内部用一个 Map 存各种类型的东西，靠键上的类型参数保证存取一致。

它**故意没有重写 `equals`**：按实例比较，两个同名的扩展点是不同的扩展点。这样别人不可能通过 `ExtensionPoint.of("model-provider", ...)` 伪造一个内核的扩展点。

#### `kernel/ExtensionPoints`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/ExtensionPoints.java
package com.pubbge.liharness.kernel;

import com.pubbge.liharness.llm.ModelProvider;

/** 内核定义的扩展点。 */
public final class ExtensionPoints {

    /** 模型服务商。名字即 {@code ModelId} 的服务商部分。 */
    public static final ExtensionPoint<ModelProvider> MODEL_PROVIDER =
        ExtensionPoint.of("model-provider", ModelProvider.class);

    private ExtensionPoints() {
    }
}
```

内核定义的扩展点集中放在这里。现在只有一个，后面每章会往里加。

#### `kernel/Extensions`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/Extensions.java
package com.pubbge.liharness.kernel;

import java.util.List;
import java.util.Optional;

/**
 * 某个扩展点当前生效的全部扩展。这是注册表的实时视图：插件启停之后，下一次调用就能看到变化。
 *
 * @param <T> 扩展的类型
 */
public interface Extensions<T extends Extension> {

    /** 当前全部扩展的快照，按注册顺序排列。 */
    List<T> all();

    Optional<T> find(String name);
}
```

#### `kernel/Plugin`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/Plugin.java
package com.pubbge.liharness.kernel;

import java.util.Set;

/**
 * 可插拔的能力单元。通过 {@link PluginContext} 完成的一切注册，都会在插件停用时按注册的逆序自动撤销。
 *
 * <p>实现必须有无参构造器，内核据此实例化外部插件。
 */
public interface Plugin {

    /** 全局唯一。 */
    String id();

    /** 给界面展示的一句话说明。 */
    default String description() {
        return "";
    }

    /**
     * 依赖的服务类型。全部可用时才会调用 {@link #apply}；运行中任一服务消失，本插件自动停用，
     * 服务恢复后重新应用。
     */
    default Set<Class<?>> requires() {
        return Set.of();
    }

    /**
     * 注册本插件的能力。抛出异常时，已完成的注册全部回滚，插件进入失败状态，其他插件不受影响。
     */
    void apply(PluginContext context) throws Exception;
}
```

- `apply` 声明 `throws Exception`：插件初始化时可能做各种 IO，让插件作者不用到处包装异常，内核统一处理。
- "必须有无参构造器"：将来从外部 jar 加载插件时，内核只知道类名，要用反射创建实例。

#### `kernel/PluginContext`

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/kernel/PluginContext.java
package com.pubbge.liharness.kernel;

import java.util.function.Consumer;

/**
 * 插件与内核之间唯一的通道。每个插件拿到自己的一份，返回的 {@link Registration} 都已记入插件作用域。
 *
 * <p>只能在 {@link Plugin#apply} 执行期间及插件运行期间使用；插件停用后调用会抛出 {@link IllegalStateException}。
 */
public interface PluginContext {

    String pluginId();

    /**
     * 取一个在 {@link Plugin#requires()} 中声明过的服务。
     *
     * @throws IllegalArgumentException 没有声明这个依赖
     */
    <T> T service(Class<T> type);

    /**
     * 提供一个单例服务。同一类型已有服务时，新注册的生效；撤销后回退到之前的那个。
     */
    <T> Registration provide(Class<T> type, T service);

    /**
     * 向扩展点追加一项。
     *
     * @throws IllegalStateException 扩展点内已有同名扩展
     */
    <T extends Extension> Registration register(ExtensionPoint<T> point, T extension);

    /** 读取某个扩展点的实时视图，可以是其他插件注册的扩展。 */
    <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point);

    /** 订阅某一类事件。监听器在发布者的线程上执行，抛出的异常会被记录并隔离。 */
    <E> Registration on(Class<E> eventType, Consumer<? super E> listener);

    /** 登记插件停用时要执行的清理，例如关闭线程池、断开外部连接。 */
    void onDispose(Runnable cleanup);
}
```

**`service()` 只能取 `requires()` 里声明过的服务。** 这是为了让依赖关系是显式的、内核可以计算的。如果插件可以随手取任何服务，内核就不知道它依赖什么，也就无法在服务消失时正确地停用它。

**`provide` 的语义是"栈"**：同一个类型已经有服务时，新提供的生效；撤销后回退到之前的。[第 09 章](09-jsonl-store.md)会用到：内存存储和磁盘存储两个插件都提供 `SessionStore`，后启动的那个生效。

**`on` 订阅事件，监听器在发布者的线程上执行**：同步执行，简单、顺序确定；代价是监听器不能做耗时操作。需要耗时的插件自己开线程（[第 14 章](14-compaction.md)的压缩插件就是这样）。

#### `llm/ModelProvider`

继承 `Extension`。`name()` 原来就有，现在变成了从 `Extension` 继承来的：

```diff
--- a/backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelProvider.java
+++ b/backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelProvider.java
@@ -1,13 +1,12 @@
 package com.pubbge.liharness.llm;
 
 import com.pubbge.liharness.kernel.ConfigurationException;
+import com.pubbge.liharness.kernel.Extension;
 import java.util.List;
 import java.util.Optional;
 
 /** 一个模型服务商。{@link #name()} 即 {@link ModelId#provider()}。 */
-public interface ModelProvider {
-
-    String name();
+public interface ModelProvider extends Extension {
 
     String displayName();
 
```

#### `llm/ModelCatalog`

注释里写明"由内核提供"：

```java
// backend/liharness-api/src/main/java/com/pubbge/liharness/llm/ModelCatalog.java
package com.pubbge.liharness.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.util.List;

/** 汇总所有已注册的模型服务商，把 {@link ModelId} 解析成可调用的模型。由内核提供。 */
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

### 3. `runtime`：内核实现

#### `kernel/EventBus`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/EventBus.java
package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Registration;
import java.lang.System.Logger.Level;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 进程内的同步事件总线。按事件的运行时类型分发，订阅父类型可以收到子类型的事件。
 *
 * <p>线程安全。监听器在发布者的线程上依次执行，单个监听器抛出的异常会被记录，不影响其他监听器和发布者。
 */
public final class EventBus {

    private static final System.Logger LOG = System.getLogger(EventBus.class.getName());

    private final CopyOnWriteArrayList<Subscription<?>> subscriptions = new CopyOnWriteArrayList<>();

    public void publish(Object event) {
        Objects.requireNonNull(event, "event");
        for (Subscription<?> subscription : subscriptions) {
            subscription.deliver(event);
        }
    }

    public <E> Registration subscribe(Class<E> eventType, Consumer<? super E> listener) {
        Subscription<E> subscription = new Subscription<>(eventType, listener);
        subscriptions.add(subscription);
        return () -> subscriptions.remove(subscription);
    }

    private record Subscription<E>(Class<E> type, Consumer<? super E> listener) {

        void deliver(Object event) {
            if (!type.isInstance(event)) {
                return;
            }
            try {
                listener.accept(type.cast(event));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "事件监听器处理 " + event.getClass().getSimpleName() + " 时出错", e);
            }
        }
    }
}
```

- 按**运行时类型**分发：`type.isInstance(event)`，订阅父类型能收到子类型的事件。
- **`CopyOnWriteArrayList`**：写时复制。每次订阅、取消订阅都复制整个数组，但遍历时不加锁、不会抛 `ConcurrentModificationException`。适合"读（发布）远多于写（订阅）"的场景。监听器在发布过程中取消自己的订阅也是安全的。
- **单个监听器的异常被隔离**：记录日志后继续通知其他监听器，发布者也感知不到。一个插件的监听器写错了，不会影响别的插件和内核。
- 用 `System.Logger`（JDK 9 起自带的日志门面）而不是 SLF4J：runtime 不引入任何日志依赖。在 Spring Boot 里运行时，它的输出会被桥接到 Spring 的日志系统。

#### `kernel/ExtensionRegistry`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/ExtensionRegistry.java
package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Extension;
import com.pubbge.liharness.kernel.ExtensionPoint;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Registration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** 所有扩展点的注册表。线程安全；读取走快照，不会因并发注册而失败。 */
public final class ExtensionRegistry {

    private final Map<ExtensionPoint<?>, CopyOnWriteArrayList<Extension>> points = new ConcurrentHashMap<>();

    /**
     * @throws IllegalStateException 扩展点内已有同名扩展
     */
    public <T extends Extension> Registration register(ExtensionPoint<T> point, T extension) {
        T checked = point.type().cast(extension);
        CopyOnWriteArrayList<Extension> list = slot(point);
        synchronized (list) {
            for (Extension existing : list) {
                if (existing.name().equals(checked.name())) {
                    throw new IllegalStateException(point.name() + " 中已有名为 " + checked.name() + " 的扩展");
                }
            }
            list.add(checked);
        }
        return () -> list.remove(checked);
    }

    public <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point) {
        return new LiveExtensions<>(point.type(), slot(point));
    }

    private CopyOnWriteArrayList<Extension> slot(ExtensionPoint<?> point) {
        return points.computeIfAbsent(point, p -> new CopyOnWriteArrayList<>());
    }

    private record LiveExtensions<T extends Extension>(Class<T> type, List<Extension> source) implements Extensions<T> {

        @Override
        public List<T> all() {
            return source.stream().map(type::cast).toList();
        }

        @Override
        public Optional<T> find(String name) {
            return source.stream().filter(e -> e.name().equals(name)).map(type::cast).findFirst();
        }
    }
}
```

- 每个扩展点一个 `CopyOnWriteArrayList`，`computeIfAbsent` 按需创建。
- **注册时检查重名要加锁**：检查和添加必须是原子的，否则两个线程可能同时通过检查。读取不加锁。
- `point.type().cast(extension)`：泛型在运行时被擦除，这里用 `Class.cast` 做一次真正的运行时检查。
- `LiveExtensions` 持有的是**列表本身**而不是拷贝，所以它是实时视图；`all()` 每次返回当前内容的快照。

#### `kernel/ServiceRegistry`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/ServiceRegistry.java
package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Registration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 单例服务表。同一类型可以有多个提供者，按栈的方式管理：最后提供的生效，撤销后回退到前一个。
 *
 * <p>线程安全。某个类型从无到有、从有到无时发布 {@link ServiceChanged}，插件宿主据此启停依赖它的插件。
 * 事件在释放锁之后发布，监听器可以安全地再次调用本类。
 */
public final class ServiceRegistry {

    private final EventBus events;
    private final Map<Class<?>, List<Object>> stacks = new HashMap<>();

    public ServiceRegistry(EventBus events) {
        this.events = events;
    }

    public <T> Registration provide(Class<T> type, T service) {
        T checked = type.cast(service);
        boolean appeared;
        synchronized (stacks) {
            List<Object> stack = stacks.computeIfAbsent(type, t -> new ArrayList<>());
            appeared = stack.isEmpty();
            stack.add(checked);
        }
        if (appeared) {
            events.publish(new ServiceChanged(type, true));
        }
        return () -> withdraw(type, checked);
    }

    public <T> Optional<T> find(Class<T> type) {
        synchronized (stacks) {
            List<Object> stack = stacks.get(type);
            return stack == null || stack.isEmpty() ? Optional.empty() : Optional.of(type.cast(stack.get(stack.size() - 1)));
        }
    }

    /** 某个类型当前有几个提供者。 */
    public int providerCount(Class<?> type) {
        synchronized (stacks) {
            return stacks.getOrDefault(type, List.of()).size();
        }
    }

    public boolean hasAll(Collection<Class<?>> types) {
        synchronized (stacks) {
            return types.stream().allMatch(t -> !stacks.getOrDefault(t, List.of()).isEmpty());
        }
    }

    private void withdraw(Class<?> type, Object service) {
        boolean disappeared;
        synchronized (stacks) {
            List<Object> stack = stacks.get(type);
            if (stack == null || !stack.remove(service)) {
                return;
            }
            disappeared = stack.isEmpty();
        }
        if (disappeared) {
            events.publish(new ServiceChanged(type, false));
        }
    }

    /** 某个类型的服务出现或消失。 */
    public record ServiceChanged(Class<?> type, boolean available) {
    }
}
```

- 每个类型一个栈（`List`），最后一个生效。
- **只在"从无到有"和"从有到无"时发布 `ServiceChanged`**：栈里从 1 个变成 2 个，对依赖方来说服务一直都在，不需要通知。
- **事件在释放锁之后发布**：监听器（`PluginHost.reconcile`）会回过头来调用 `hasAll`、`find`，如果在锁内发布，虽然是同一个线程可重入，但会让锁的持有时间变得不可控，也容易和其他锁形成死锁。

#### `kernel/PluginScope`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/PluginScope.java
package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Registration;
import java.lang.System.Logger.Level;
import java.util.ArrayDeque;
import java.util.Deque;

/** 记录一个插件的全部注册和清理动作，关闭时按逆序撤销。关闭后不再接受新的注册。 */
final class PluginScope implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(PluginScope.class.getName());

    private final String pluginId;
    private final Deque<Registration> registrations = new ArrayDeque<>();
    private boolean closed;

    PluginScope(String pluginId) {
        this.pluginId = pluginId;
    }

    /**
     * @throws IllegalStateException 作用域已关闭
     */
    synchronized Registration track(Registration registration) {
        if (closed) {
            registration.close();
            throw new IllegalStateException("插件 " + pluginId + " 已停用，不能再注册");
        }
        registrations.push(registration);
        return registration;
    }

    /** 逆序撤销。单个撤销失败会被记录，不影响其余撤销。 */
    @Override
    public void close() {
        Deque<Registration> toClose;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            toClose = new ArrayDeque<>(registrations);
            registrations.clear();
        }
        for (Registration registration : toClose) {
            try {
                registration.close();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "撤销插件 " + pluginId + " 的注册时出错", e);
            }
        }
    }
}
```

- `ArrayDeque` 当栈用：`push` 压栈，遍历时从栈顶开始，正好是逆序。
- **关闭后再注册会立即撤销并抛异常**：插件可能在后台线程里迟迟才注册东西，那时插件已经停用了，不能让这个注册漏网。
- 单个撤销失败只记日志，继续撤销其余的：尽最大努力清理干净。

#### `kernel/ScopedPluginContext`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/ScopedPluginContext.java
package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Extension;
import com.pubbge.liharness.kernel.ExtensionPoint;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.kernel.Registration;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** 交给单个插件的 {@link PluginContext}，所有注册都记入该插件的 {@link PluginScope}。 */
final class ScopedPluginContext implements PluginContext {

    private final Plugin plugin;
    private final PluginScope scope;
    private final ExtensionRegistry extensions;
    private final ServiceRegistry services;
    private final EventBus events;
    private final Set<Class<?>> provided = new HashSet<>();

    ScopedPluginContext(Plugin plugin, PluginScope scope, ExtensionRegistry extensions, ServiceRegistry services,
            EventBus events) {
        this.plugin = plugin;
        this.scope = scope;
        this.extensions = extensions;
        this.services = services;
        this.events = events;
    }

    @Override
    public String pluginId() {
        return plugin.id();
    }

    @Override
    public <T> T service(Class<T> type) {
        if (!plugin.requires().contains(type)) {
            throw new IllegalArgumentException("插件 " + plugin.id() + " 没有在 requires() 中声明 " + type.getSimpleName());
        }
        return services.find(type)
            .orElseThrow(() -> new IllegalStateException(type.getSimpleName() + " 当前不可用"));
    }

    @Override
    public <T> Registration provide(Class<T> type, T service) {
        synchronized (provided) {
            provided.add(type);
        }
        return scope.track(services.provide(type, service));
    }

    @Override
    public <T extends Extension> Registration register(ExtensionPoint<T> point, T extension) {
        return scope.track(extensions.register(point, extension));
    }

    @Override
    public <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point) {
        return extensions.extensions(point);
    }

    @Override
    public <E> Registration on(Class<E> eventType, Consumer<? super E> listener) {
        return scope.track(events.subscribe(eventType, listener));
    }

    @Override
    public void onDispose(Runnable cleanup) {
        scope.track(cleanup::run);
    }

    /** 本插件提供过的服务类型，宿主据此找出依赖它的插件。 */
    Set<Class<?>> providedServices() {
        synchronized (provided) {
            return Set.copyOf(provided);
        }
    }
}
```

每个插件拿到自己的一份。所有注册方法都是"调用底层注册表，再把返回的 `Registration` 交给作用域"。`onDispose(cleanup)` 也是一样：把清理动作包装成一个 `Registration`（`cleanup::run`）放进作用域，停用时它会按逆序被"撤销"，也就是执行。

`providedServices()` 记录这个插件提供过哪些服务类型，`PluginHost` 停用它时要知道"谁会因此失去依赖"。

#### `kernel/PluginState`、`PluginStatus`、`PluginStateChanged`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/PluginState.java
package com.pubbge.liharness.runtime.kernel;

/** 插件的生命周期状态。 */
public enum PluginState {
    /** 已安装并启用，等待 {@code requires()} 中的服务全部可用。 */
    WAITING,
    /** {@code apply} 已成功执行，注册全部生效。 */
    ACTIVE,
    /** {@code apply} 抛出异常，注册已回滚。 */
    FAILED,
    /** 被用户停用。 */
    DISABLED
}
```

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/PluginStatus.java
package com.pubbge.liharness.runtime.kernel;

/**
 * 插件当前的状态，供界面和诊断信息使用。
 *
 * @param error 处于 FAILED 时的失败原因，否则为 null
 */
public record PluginStatus(String id, String description, PluginState state, String error) {
}
```

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/PluginStateChanged.java
package com.pubbge.liharness.runtime.kernel;

/** 插件状态变化时发布到事件总线。 */
public record PluginStateChanged(PluginStatus status) {
}
```

#### `kernel/PluginHost`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/kernel/PluginHost.java
package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.Registration;
import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理插件的生命周期：安装、按依赖启动、停用。
 *
 * <p>状态只在持有锁时变更。依赖的服务出现或消失时自动启停相关插件：停用一个插件前，
 * 先停掉会因此失去依赖的插件；全部关闭时按启动的逆序进行。
 *
 * <p>插件在 {@code apply} 中提供服务会触发新一轮评估；正在评估时的再次请求只做标记，
 * 由当前这一轮在结束前重新评估，避免重入。
 */
public final class PluginHost implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(PluginHost.class.getName());

    private final ExtensionRegistry extensions;
    private final ServiceRegistry services;
    private final EventBus events;
    private final Registration serviceWatch;

    private final Object lock = new Object();
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final List<Entry> activationOrder = new ArrayList<>();
    private boolean reconciling;
    private boolean dirty;

    public PluginHost(ExtensionRegistry extensions, ServiceRegistry services, EventBus events) {
        this.extensions = extensions;
        this.services = services;
        this.events = events;
        this.serviceWatch = events.subscribe(ServiceRegistry.ServiceChanged.class, changed -> reconcile());
    }

    /**
     * 安装插件。依赖已满足时立即应用。
     *
     * @throws IllegalStateException 已有同 id 的插件
     */
    public void install(Plugin plugin) {
        synchronized (lock) {
            if (entries.containsKey(plugin.id())) {
                throw new IllegalStateException("已经安装了 id 为 " + plugin.id() + " 的插件");
            }
            Entry entry = new Entry(plugin);
            entries.put(plugin.id(), entry);
            entry.state = PluginState.WAITING;
            announce(entry);
        }
        reconcile();
    }

    /**
     * 启用。失败过的插件也会重新尝试。
     *
     * @throws IllegalArgumentException 没有这个插件
     */
    public PluginStatus enable(String pluginId) {
        synchronized (lock) {
            Entry entry = entry(pluginId);
            if (entry.state == PluginState.DISABLED || entry.state == PluginState.FAILED) {
                entry.state = PluginState.WAITING;
                entry.error = null;
                announce(entry);
            }
        }
        reconcile();
        return status(pluginId);
    }

    /**
     * 停用，撤销该插件的全部注册。
     *
     * @throws IllegalArgumentException 没有这个插件
     */
    public PluginStatus disable(String pluginId) {
        synchronized (lock) {
            Entry entry = entry(pluginId);
            deactivate(entry);
            entry.state = PluginState.DISABLED;
            entry.error = null;
            announce(entry);
        }
        reconcile();
        return status(pluginId);
    }

    /** 全部插件，按安装顺序排列。 */
    public List<PluginStatus> statuses() {
        synchronized (lock) {
            return entries.values().stream().map(Entry::status).toList();
        }
    }

    /**
     * @throws IllegalArgumentException 没有这个插件
     */
    public PluginStatus status(String pluginId) {
        synchronized (lock) {
            return entry(pluginId).status();
        }
    }

    /** 按启动的逆序停用全部插件。 */
    @Override
    public void close() {
        serviceWatch.close();
        synchronized (lock) {
            List<Entry> order = new ArrayList<>(activationOrder);
            Collections.reverse(order);
            for (Entry entry : order) {
                deactivate(entry);
                entry.state = PluginState.WAITING;
            }
        }
    }

    /** 让每个插件的状态与当前可用的服务一致，直到不再变化。 */
    private void reconcile() {
        synchronized (lock) {
            if (reconciling) {
                dirty = true;
                return;
            }
            reconciling = true;
            try {
                do {
                    dirty = false;
                    List<Entry> active = new ArrayList<>(activationOrder);
                    Collections.reverse(active);
                    for (Entry entry : active) {
                        if (entry.state == PluginState.ACTIVE && !services.hasAll(entry.plugin.requires())) {
                            deactivate(entry);
                            entry.state = PluginState.WAITING;
                            announce(entry);
                        }
                    }
                    for (Entry entry : List.copyOf(entries.values())) {
                        if (entry.state == PluginState.WAITING && services.hasAll(entry.plugin.requires())) {
                            activate(entry);
                        }
                    }
                } while (dirty);
            } finally {
                reconciling = false;
            }
        }
    }

    private void activate(Entry entry) {
        String id = entry.plugin.id();
        PluginScope scope = new PluginScope(id);
        ScopedPluginContext context = new ScopedPluginContext(entry.plugin, scope, extensions, services, events);
        try {
            entry.plugin.apply(context);
            entry.scope = scope;
            entry.context = context;
            entry.state = PluginState.ACTIVE;
            entry.error = null;
            activationOrder.add(entry);
        } catch (Exception | LinkageError e) {
            scope.close();
            entry.state = PluginState.FAILED;
            entry.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            LOG.log(Level.WARNING, "插件 " + id + " 启动失败", e);
        }
        announce(entry);
    }

    /** 撤销插件的全部注册。会因此失去依赖的插件先被停用。调用方负责设置之后的状态。 */
    private void deactivate(Entry entry) {
        if (entry.state != PluginState.ACTIVE) {
            return;
        }
        Set<Class<?>> provided = entry.context.providedServices();
        List<Entry> dependents = new ArrayList<>(activationOrder);
        Collections.reverse(dependents);
        for (Entry other : dependents) {
            if (other != entry && other.state == PluginState.ACTIVE && losesDependency(other, provided)) {
                deactivate(other);
                other.state = PluginState.WAITING;
                announce(other);
            }
        }
        activationOrder.remove(entry);
        entry.scope.close();
        entry.scope = null;
        entry.context = null;
    }

    /** 只有当某个依赖仅由即将停用的插件提供时，才算失去依赖。 */
    private boolean losesDependency(Entry dependent, Set<Class<?>> provided) {
        return dependent.plugin.requires().stream().anyMatch(t -> provided.contains(t) && services.providerCount(t) <= 1);
    }

    private Entry entry(String pluginId) {
        Entry entry = entries.get(pluginId);
        if (entry == null) {
            throw new IllegalArgumentException("没有 id 为 " + pluginId + " 的插件");
        }
        return entry;
    }

    private void announce(Entry entry) {
        events.publish(new PluginStateChanged(entry.status()));
    }

    private static final class Entry {

        final Plugin plugin;
        PluginState state;
        String error;
        PluginScope scope;
        ScopedPluginContext context;

        Entry(Plugin plugin) {
            this.plugin = plugin;
        }

        PluginStatus status() {
            return new PluginStatus(plugin.id(), plugin.description(), state, error);
        }
    }
}
```

逐段看：

- **构造时订阅 `ServiceChanged`**：任何服务出现或消失都触发 `reconcile`。
- **`install`**：登记为 `WAITING`，然后 `reconcile`——依赖满足就立即启动。
- **`enable` / `disable`**：改状态后 `reconcile`。`disable` 先 `deactivate` 再设为 `DISABLED`。
- **所有状态变更都在 `synchronized (lock)` 里**：插件启停可能同时来自 HTTP 请求和服务变化事件。
- **`activate`**：创建作用域和上下文，调用 `apply`。成功则记入 `activationOrder`（启动顺序，停用时要逆序）；失败则关闭作用域回滚，记录原因。同时捕获 `LinkageError`：将来外部插件缺少依赖的类时抛的是 `NoClassDefFoundError`，它不是 `Exception`。
- **`deactivate`**：先停掉会因此失去依赖的其他插件（递归），再关闭自己的作用域。`losesDependency` 判断时考虑了 `providerCount`：如果某个服务还有别的提供者，依赖方不受影响。
- **`close`**：应用退出时按启动的逆序停用全部插件。
- **`announce`**：每次状态变化发布 `PluginStateChanged`，将来界面可以订阅它。

#### `llm/ProviderModelCatalog`

从 server 移到 runtime，构造参数从固定的列表变成扩展点的实时视图：

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/llm/ProviderModelCatalog.java
package com.pubbge.liharness.runtime.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.llm.ResolvedModel;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** 内核提供的 {@link ModelCatalog}，汇总 {@code MODEL_PROVIDER} 扩展点上的全部服务商。 */
public final class ProviderModelCatalog implements ModelCatalog {

    /** 不联网的演示服务商。只在没有其他可用模型时作为兜底。 */
    static final String FALLBACK_PROVIDER = "mock";

    private final Extensions<ModelProvider> providers;

    public ProviderModelCatalog(Extensions<ModelProvider> providers) {
        this.providers = providers;
    }

    @Override
    public List<ModelProvider> providers() {
        return providers.all();
    }

    @Override
    public ModelId defaultModel() {
        return providers.all().stream()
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
        ModelProvider provider = providers.find(id.provider()).orElseThrow();
        ModelInfo info = provider.models().stream().filter(m -> m.name().equals(id.model())).findFirst().orElseThrow();
        return new ResolvedModel(id, info, provider.open(id.model()));
    }

    private Optional<String> problemWith(ModelId id) {
        Optional<ModelProvider> provider = providers.find(id.provider());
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

#### `Harness`

```java
// backend/liharness-runtime/src/main/java/com/pubbge/liharness/runtime/Harness.java
package com.pubbge.liharness.runtime;

import com.pubbge.liharness.kernel.Extension;
import com.pubbge.liharness.kernel.ExtensionPoint;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.runtime.kernel.EventBus;
import com.pubbge.liharness.runtime.kernel.ExtensionRegistry;
import com.pubbge.liharness.runtime.kernel.PluginHost;
import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
import com.pubbge.liharness.runtime.llm.ProviderModelCatalog;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 一个运行中的 LiHarness 实例：内核、内核服务和已安装的插件。
 *
 * <p>启动时先把内核服务（{@link ModelCatalog}）注册到服务表，再按顺序安装插件。外层（如 HTTP 服务）只通过这个类访问内核。
 */
public final class Harness implements AutoCloseable {

    private final EventBus events;
    private final ExtensionRegistry extensions;
    private final ServiceRegistry services;
    private final PluginHost plugins;
    private final ModelCatalog models;

    private Harness(Builder builder) {
        this.events = new EventBus();
        this.extensions = new ExtensionRegistry();
        this.services = new ServiceRegistry(events);
        this.models = new ProviderModelCatalog(extensions.extensions(ExtensionPoints.MODEL_PROVIDER));
        this.plugins = new PluginHost(extensions, services, events);

        services.provide(ModelCatalog.class, models);
        builder.plugins.forEach(plugins::install);
    }

    public static Builder builder() {
        return new Builder();
    }

    public PluginHost plugins() {
        return plugins;
    }

    public ModelCatalog models() {
        return models;
    }

    public <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point) {
        return extensions.extensions(point);
    }

    /** 当前生效的某类服务，可能由插件提供。 */
    public <T> Optional<T> service(Class<T> type) {
        return services.find(type);
    }

    /** 订阅插件状态等事件。 */
    public EventBus events() {
        return events;
    }

    /** 按启动的逆序停用插件。 */
    @Override
    public void close() {
        plugins.close();
    }

    public static final class Builder {

        private final List<Plugin> plugins = new ArrayList<>();

        private Builder() {
        }

        /** 按给定顺序安装。 */
        public Builder plugins(List<? extends Plugin> plugins) {
            this.plugins.addAll(plugins);
            return this;
        }

        public Harness start() {
            return new Harness(this);
        }
    }
}
```

- 构造器是私有的，只能通过 `Builder` 创建。后面几章 `Harness` 的构造参数会越来越多（配置目录、工作区……），Builder 让调用方只写自己关心的。
- **先注册内核服务，再安装插件**：插件的 `requires()` 依赖内核服务时，安装那一刻就能满足。

### 4. `plugins`：把服务商变成插件

#### `mock/MockPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/mock/MockPlugin.java
package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记一个不联网的服务商 {@code mock}，用于没有配置任何模型时试用，以及自动化测试。 */
public final class MockPlugin implements Plugin {

    @Override
    public String id() {
        return "mock";
    }

    @Override
    public String description() {
        return "不联网的演示模型";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.MODEL_PROVIDER, new MockModelProvider());
    }
}
```

`MockModelProvider` 改回包内可见（去掉类上的 `public`）：现在只有 `MockPlugin` 需要创建它。

#### `openai/OpenAiPlugin`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiPlugin.java
package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.net.http.HttpClient;
import java.time.Duration;

/**
 * 为每个预置的服务商登记一个 {@link OpenAiCompatibleProvider}。
 * DeepSeek、通义、Kimi、GLM、Ollama 等兼容 OpenAI Chat Completions 接口的服务都走这里。
 */
public final class OpenAiPlugin implements Plugin {

    public static final String ID = "openai";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "接入兼容 OpenAI Chat Completions 接口的模型服务";
    }

    @Override
    public void apply(PluginContext context) {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        IdleWatch idleWatch = new IdleWatch();
        context.onDispose(idleWatch::close);
        for (OpenAiSettings.Provider provider : OpenAiSettings.PRESET.providers()) {
            context.register(ExtensionPoints.MODEL_PROVIDER,
                new OpenAiCompatibleProvider(provider, System::getenv, http, idleWatch));
        }
    }
}
```

`HttpClient` 和 `IdleWatch` 由插件创建，所有服务商共用。`IdleWatch` 登记了清理动作，插件停用时后台线程会被关闭——上一章遗留的问题解决了。

服务商列表暂时用预置的 `PRESET`（DeepSeek），下一章改成从配置文件读取。

#### `openai/OpenAiCompatibleProvider`

改回包内可见，`IdleWatch` 从构造器传入：

```diff
--- a/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiCompatibleProvider.java
+++ b/backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/openai/OpenAiCompatibleProvider.java
@@ -11,7 +11,7 @@
 import java.util.function.Function;
 
 /** 一个兼容 OpenAI 接口的服务商。API Key 每次 {@link #open} 时从环境变量现取。 */
-public final class OpenAiCompatibleProvider implements ModelProvider {
+final class OpenAiCompatibleProvider implements ModelProvider {
 
     static final int CONTEXT_WINDOW = 128_000;
     static final int MAX_OUTPUT_TOKENS = 8_192;
@@ -19,12 +19,14 @@
     private final OpenAiSettings.Provider settings;
     private final Function<String, String> environment;
     private final HttpClient http;
-    private final IdleWatch idleWatch = new IdleWatch();
+    private final IdleWatch idleWatch;
 
-    public OpenAiCompatibleProvider(OpenAiSettings.Provider settings, Function<String, String> environment, HttpClient http) {
+    OpenAiCompatibleProvider(OpenAiSettings.Provider settings, Function<String, String> environment, HttpClient http,
+            IdleWatch idleWatch) {
         this.settings = settings;
         this.environment = environment;
         this.http = http;
+        this.idleWatch = idleWatch;
     }
 
     @Override
```

#### `BuiltinPlugins`

```java
// backend/liharness-plugins/src/main/java/com/pubbge/liharness/plugins/BuiltinPlugins.java
package com.pubbge.liharness.plugins;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.plugins.mock.MockPlugin;
import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
import java.util.List;

/** 随应用发布的插件。顺序只决定安装顺序，启动顺序由 {@link Plugin#requires()} 决定。 */
public final class BuiltinPlugins {

    private BuiltinPlugins() {
    }

    public static List<Plugin> all() {
        return List.of(
            new MockPlugin(),
            new OpenAiPlugin());
    }
}
```

随应用发布的插件清单。server 只需要知道这个清单，不需要知道每个插件的细节。

### 5. `server`

删掉 `llm` 包（三个类都不需要了），删掉 `application.yaml` 里 `openai` 那一节。`ServerConfiguration` 改名为 `HarnessConfiguration`，加上创建 `Harness` 的 bean：

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/HarnessConfiguration.java
package com.pubbge.liharness.server;

import com.pubbge.liharness.plugins.BuiltinPlugins;
import com.pubbge.liharness.runtime.Harness;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 启动内核并安装内置插件。内核是普通 Java 对象，Spring 只负责创建它、在退出时关闭它。 */
@Configuration(proxyBeanMethods = false)
class HarnessConfiguration {

    @Bean(destroyMethod = "close")
    Harness harness() {
        return Harness.builder()
            .plugins(BuiltinPlugins.all())
            .start();
    }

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

`destroyMethod = "close"`：Spring 关闭时调用 `Harness.close()`，按逆序停用全部插件。

`ChatController` 从依赖 `ModelCatalog` 改成依赖 `Harness`：

```diff
--- a/backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ChatController.java
+++ b/backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ChatController.java
@@ -8,9 +8,9 @@
 import com.pubbge.liharness.llm.ChatResponse;
 import com.pubbge.liharness.llm.FinishReason;
 import com.pubbge.liharness.llm.Message;
-import com.pubbge.liharness.llm.ModelCatalog;
 import com.pubbge.liharness.llm.ResolvedModel;
 import com.pubbge.liharness.llm.TokenUsage;
+import com.pubbge.liharness.runtime.Harness;
 import java.io.IOException;
 import java.io.UncheckedIOException;
 import java.util.ArrayList;
@@ -37,12 +37,12 @@
 @RestController
 class ChatController {
 
-    private final ModelCatalog models;
+    private final Harness harness;
     private final ExecutorService executor;
     private final Map<String, CancellationToken> running = new ConcurrentHashMap<>();
 
-    ChatController(ModelCatalog models, ExecutorService turnExecutor) {
-        this.models = models;
+    ChatController(Harness harness, ExecutorService turnExecutor) {
+        this.harness = harness;
         this.executor = turnExecutor;
     }
 
@@ -52,7 +52,7 @@
     @PostMapping("/api/chat")
     SseEmitter chat(@RequestBody Conversation request) {
         List<Message> messages = toMessages(request);
-        ResolvedModel model = models.resolve(models.defaultModel());
+        ResolvedModel model = harness.models().resolve(harness.models().defaultModel());
         String turnId = UUID.randomUUID().toString();
         CancellationToken cancel = new CancellationToken();
         running.put(turnId, cancel);
```

新建 `ControlController`，提供查看和启停插件的接口：

```java
// backend/liharness-server/src/main/java/com/pubbge/liharness/server/web/ControlController.java
package com.pubbge.liharness.server.web;

import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.kernel.PluginStatus;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 插件的查看与启停。 */
@RestController
class ControlController {

    private final Harness harness;

    ControlController(Harness harness) {
        this.harness = harness;
    }

    @GetMapping("/api/plugins")
    List<PluginStatus> plugins() {
        return harness.plugins().statuses();
    }

    @PutMapping("/api/plugins/{id}")
    PluginStatus setPluginEnabled(@PathVariable String id, @RequestBody Switch request) {
        return request.enabled() ? harness.plugins().enable(id) : harness.plugins().disable(id);
    }

    record Switch(boolean enabled) {
    }
}
```

`ApiExceptionHandler` 加上 `IllegalArgumentException` → 404（插件不存在时 `PluginHost` 抛这个异常）：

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

    /** 引用的回合、插件不存在。 */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> notFound(IllegalArgumentException e) {
        return body(HttpStatus.NOT_FOUND, e.getMessage());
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

无。本章的效果用 curl 验证。

## 验证

```bash
./mvnw -q package -DskipTests
export DEEPSEEK_API_KEY=sk-你的Key
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev
```

查看插件：

```bash
curl -s http://127.0.0.1:8765/api/plugins -H "Authorization: Bearer dev-token"
# [{"id":"mock",...,"state":"ACTIVE"},{"id":"openai",...,"state":"ACTIVE"}]
```

停用 openai，然后提问，第一个事件里的模型变成了 `mock/echo`：

```bash
curl -s -X PUT http://127.0.0.1:8765/api/plugins/openai \
  -H "Authorization: Bearer dev-token" -H "Content-Type: application/json" \
  -d '{"enabled":false}'
# {"id":"openai",...,"state":"DISABLED"}
```

再停用 mock，提问返回 422 `{"message":"没有可用的模型"}`。重新启用任意一个，立即恢复。

整个过程不需要重启。在桌面应用里提问，也能看到回答下面的模型名跟着变。

## 常见问题

**插件状态是 `FAILED`。** `error` 字段里是 `apply` 抛出的异常消息，后端日志里有完整堆栈。

**plugins 模块里 import 不到 `com.pubbge.liharness.runtime` 的类。** 这是对的：插件只能依赖 api。需要内核提供什么，就在 api 里定义接口，由 runtime 实现。

## 小结

现在每一种能力都是一个插件，挂在扩展点上，可以在运行时装卸；插件之间通过服务协作，内核按依赖关系自动启停。这个模型会贯穿后面所有章节。

插件现在还没有配置：服务商是写死的 `PRESET`，Key 只能放在环境变量里，停用的插件重启后又会启用。→ [第 06 章](06-settings.md)：配置文件与设置页。

<!-- nav:start -->
---

[目录](README.md) · 上一章：[04 取消与错误处理](04-cancel-and-errors.md) · 下一章：[06 配置文件与设置页](06-settings.md)
<!-- nav:end -->
