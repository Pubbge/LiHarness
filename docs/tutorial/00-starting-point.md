# 00 起点：工程骨架

## 本章目标

不写新代码。弄清楚起点已经有什么、每样东西为什么在那里，然后把它跑起来。

做完之后：打开桌面应用，窗口先显示"正在启动后端…"，几秒后进入聊天界面；发一句话，助手回答"还没有接入模型。"——这句话是前端自己写死的，下一章换成真正的模型回答。

## 起点的文件

```
LiHarness/
├── pom.xml                                  # Maven 父工程
├── backend/liharness-server/
│   ├── pom.xml
│   └── src/main/
│       ├── java/com/pubbge/liharness/server/
│       │   ├── LiHarnessServer.java         # 启动类
│       │   ├── ServerProperties.java        # 启动参数
│       │   ├── ServerConfiguration.java     # 共用的定时线程
│       │   ├── security/TokenAuthFilter.java
│       │   ├── lifecycle/ParentProcessWatchdog.java
│       │   └── web/
│       │       ├── SystemController.java    # /api/health、/api/admin/shutdown
│       │       ├── ApiExceptionHandler.java
│       │       └── BadRequestException.java
│       └── resources/application.yaml
└── desktop/
    ├── src-tauri/                           # Rust：拉起和回收 Java 进程
    └── src/                                 # React 前端
```

整体关系：

```mermaid
flowchart LR
    subgraph Tauri["桌面应用（Tauri）"]
        Rust["Rust 进程管家<br/>backend.rs"]
        UI["React 前端"]
    end
    Java["Java 后端<br/>Spring Boot"]
    Rust -- "1. java -jar 启动<br/>传端口、令牌、父进程号" --> Java
    Rust -- "2. 轮询 /api/health 直到就绪" --> Java
    Rust -- "3. 把地址和令牌交给前端" --> UI
    UI -- "4. HTTP + Bearer 令牌" --> Java
```

为什么是"Tauri 窗口 + 单独的 Java 进程"：智能体逻辑用 Java 写，界面用 Web 技术写，两者之间用本机 HTTP 通信。Tauri 比 Electron 小得多，它的 Rust 部分只负责进程生命周期，不承载业务逻辑。这样后端可以脱离桌面单独运行和调试（下面就会用到），也可以将来部署成服务器。

## 后端骨架

### Maven 父工程

`pom.xml` 是父工程，现在只有 `liharness-server` 一个模块。[第 04 章](04-cancel-and-errors.md)和[第 08 章](08-tools.md)会陆续加入 `liharness-api`、`liharness-runtime`、`liharness-plugins`。

父工程里几个值得注意的配置：

- `maven.compiler.release=17`：用 JDK 17 的语法和 API（record、switch 表达式、文本块、`instanceof` 模式匹配都会用到）。
- 导入 `spring-boot-dependencies` 作为 BOM：只借用它的版本清单，子模块引用 Jackson、JUnit 等依赖时不用写版本号。
- 编译参数 `<parameters>true</parameters>`：保留方法参数名。Spring 把 JSON 请求体或配置绑定到 **record** 时要靠参数名匹配字段，少了它会绑定失败。

### `ServerProperties`：启动参数

```java
@ConfigurationProperties("liharness")
public record ServerProperties(Path dataDir, String token, Long parentPid) {
}
```

`application.yaml` 里 `liharness.*` 下的值会绑定到这个 record。用 record 而不是带 setter 的类：配置在启动后不应该被修改，record 天生不可变。

`application.yaml` 有两个 profile：

| profile | 谁用 | 端口 | 令牌 | 数据目录 |
|---|---|---|---|---|
| `dev` | 你在 IDE 或命令行里直接运行 | 固定 8765 | 固定 `dev-token` | `~/.liharness-dev` |
| `standalone` | 桌面应用启动后端时 | Rust 随机分配 | Rust 每次随机生成 | 应用数据目录 |

`dev` 让你不打开桌面应用也能用 curl 调试后端，后面每一章的验证都会用它。

### `TokenAuthFilter`：令牌校验

后端只监听 `127.0.0.1`，局域网访问不到。但同一台电脑上的其他程序、甚至你浏览器里打开的网页，都可以请求 `127.0.0.1:端口`。后端将来能读写文件、执行命令，所以必须确认请求来自我们自己的界面。

做法：Rust 每次启动时生成一个随机令牌，通过环境变量 `LIHARNESS_TOKEN` 传给 Java（环境变量用 `ps` 看不到，命令行参数能看到），同时交给前端。前端每个请求都带 `Authorization: Bearer <令牌>`，过滤器比对不上就返回 401。

比较用的是 `MessageDigest.isEqual`，它的耗时与内容无关（常量时间），避免攻击者通过响应快慢逐位猜出令牌。

### `ParentProcessWatchdog`：父进程看门狗

正常退出时，Rust 会请求 `/api/admin/shutdown` 让后端优雅关闭。但如果桌面应用被强制结束（比如在活动监视器里杀掉），Rust 来不及通知，Java 进程就会变成孤儿一直占着端口。

看门狗每 2 秒检查一次父进程（Rust 通过 `LIHARNESS_PARENT_PID` 告诉 Java）是否还活着，不在了就自己关闭。`dev` profile 没有父进程号，看门狗什么也不做。

### `SystemController`：健康检查与关闭

- `GET /api/health`：Rust 启动 Java 后反复请求它，返回 200 说明后端就绪。
- `POST /api/admin/shutdown`：先返回 202，再在另一个线程里关闭应用。如果在当前线程直接关闭，响应可能还没发出去连接就断了。

### `ApiExceptionHandler`：统一的错误响应

所有错误都以 `{"message": "..."}` 的形式返回，前端直接把 `message` 显示出来。起点只处理 `BadRequestException`（400），后面每章会加新的映射。

## 桌面外壳

`desktop/src-tauri/src/backend.rs` 负责 Java 进程的一生：回收上次残留的进程 → 找空闲端口 → 生成令牌 → `java -jar` 启动 → 轮询健康检查 → 把连接信息交给前端 → 应用关闭时请求后端退出。这部分代码整个教程都不会改动，文件开头的注释写得很详细，感兴趣可以读一读。

它默认启动 `backend/liharness-server/target/liharness-server.jar`。**所以每次改完后端代码，都要重新打包 jar，再重启桌面应用。**

后端的日志写在应用数据目录的 `logs/backend.log`，macOS 上是 `~/Library/Application Support/com.pubbge.liharness/logs/backend.log`。

## 前端

| 文件 | 作用 |
|---|---|
| `main.tsx` | 入口，初始化主题 |
| `App.tsx` | 订阅后端状态：没就绪时显示启动画面，就绪后显示聊天界面 |
| `api/client.ts` | `apiFetch`：所有后端请求的唯一入口，自动拼地址、带令牌；`call`：发请求并解析 JSON，失败时抛出带后端说明的错误 |
| `api/types.ts` | 前后端共用的类型 |
| `Chat.tsx` | 聊天界面，现在只会回一句固定的话 |
| `components/Composer.tsx` | 输入框 |
| `components/Markdown.tsx`、`Icon.tsx` | 简化版 Markdown 渲染、图标 |

前端请求后端用的是 Tauri HTTP 插件的 `fetch`，而不是浏览器自带的：请求由 Rust 发出，没有跨域问题，后端不用配置 CORS；能访问的地址由 `capabilities/default.json` 白名单限制为 `127.0.0.1`。

## 运行

```bash
# 1. 打包后端
./mvnw -q package -DskipTests

# 2. 启动桌面应用（第一次会编译 Rust，需要几分钟）
cd desktop
npm install
npm run tauri dev
```

## 验证

1. 窗口先显示"正在启动后端…"，几秒后进入聊天界面。
2. 输入任意内容，助手回答"还没有接入模型。"
3. 关掉窗口后，用 `ps aux | grep liharness-server` 确认没有残留的 Java 进程。

再单独用 `dev` profile 运行后端，熟悉一下之后每章都会用到的调试方式：

```bash
java -jar backend/liharness-server/target/liharness-server.jar --spring.profiles.active=dev

# 另开一个终端
curl -H "Authorization: Bearer dev-token" http://127.0.0.1:8765/api/health
# {"status":"UP"}

curl http://127.0.0.1:8765/api/health
# {"message":"缺少或错误的访问令牌"}
```

## 常见问题

**窗口一直停在"正在启动后端…"，最后显示启动失败。** 先看 `backend.log`。最常见的原因是没有打包 jar，或者 `java` 不是 17 及以上版本。可以用环境变量 `LIHARNESS_JAVA` 指定 java 的完整路径。

**改了后端代码但没有生效。** 桌面应用启动的是打包好的 jar，要重新执行 `./mvnw -q package -DskipTests`，再重启 `npm run tauri dev`。

## 下一章

接入真正的模型：后端用 `HttpClient` 调用 DeepSeek 的接口，把回答返回给界面。

<!-- nav:start -->
---

[目录](README.md) · 下一章：[01 直接调用模型](01-call-model.md)
<!-- nav:end -->
