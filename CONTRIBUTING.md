# 参与贡献 LiHarness

谢谢你愿意参与！LiHarness 既是一个**软件项目**，也是一套**教程**，代码和文档的贡献同样欢迎。

## 可以贡献什么

| 类型 | 例子 |
|---|---|
| 🧩 新插件 | 新的工具、模型服务商、提示词段落、观测面板、Agent |
| 📖 教程勘误 | 错别字、讲错的概念、跑不通的步骤、过时的依赖版本 |
| 🧭 踩坑记录 | Windows / Linux 上的环境问题与解决办法 |
| 🐛 Bug 修复 | 先开 Issue 描述复现步骤，再提 PR |
| 💡 设计讨论 | 涉及插件契约或架构的改动，先开 Issue 讨论，必要时补一份 ADR |

## 开发环境

- JDK 17（推荐 Temurin）
- Node.js 20+
- Rust stable，以及 [Tauri 2 的系统依赖](https://v2.tauri.app/start/prerequisites/)

构建和运行见 [README](README.md#快速开始)，各部分的细节见 [开发者指南](docs/developer-guide.md)。

## 提交前自检

```bash
./mvnw -q verify                          # 后端编译 + 测试
cd desktop && npm test && npm run build   # 前端测试 + 类型检查与构建
cd src-tauri && cargo clippy -- -D warnings
```

## 分支与提交规范

- 从 `main` 拉分支：`feat/xxx`、`fix/xxx`、`plugin/xxx`、`docs/xxx`
- 提交信息遵循 [Conventional Commits](https://www.conventionalcommits.org/zh-hans/)：

```text
feat(plugins): 新增掷骰子工具
fix(runtime): 插件停用时按逆序撤销服务
feat(server): 模型测试连接返回耗时
docs(tutorial): 第 05 章补充作用域的示意图
```

- scope 取值：`api` / `runtime` / `plugins` / `server` / `desktop` / `tutorial` / `docs` / `ci`

## 架构约定（重要）

1. **只有 `liharness-server` 依赖 Spring。** `api`、`runtime`、`plugins` 是纯 Java，enforcer 插件会拦住对 Spring 的依赖。
2. **插件只依赖 `liharness-api`。** 插件需要内核提供什么，就在 api 里定义接口，由 runtime 实现。修改 api 要谨慎，并在 PR 里说明兼容性影响。
3. **新能力优先写成插件。** 通过扩展点（`ExtensionPoints`）或服务接入内核，而不是改内核；确实需要新的扩展点时，先开 Issue 讨论。
4. **插件注册的一切都要可撤销。** 一律通过 `PluginContext` 注册；需要清理的资源（线程、子进程、连接）用 `onDispose` 登记。
5. **会话只追加。** 新的信息记成新的事件类型或新的字段，不修改已有事件；落盘的事件格式只能向后兼容地演进。
6. **工具出错不中断 Agent 循环。** 返回 `ToolResult.error(...)`，把错误作为工具结果交给模型，让它自己修正。
7. **前端不执行命令。** 任何本机操作都走后端，受护栏与审批约束。

## 代码风格

- Java：4 空格缩进，遵循 [Google Java Style](https://google.github.io/styleguide/javaguide.html) 的命名约定；公开类型写 Javadoc
- 优先用 `record` 表示不可变数据，用 `sealed interface` 表示封闭的类型层次
- 代码注释只写"做什么、要注意什么"；教学性质的解释放进教程
- 不要吞异常；不要在日志里打印 API Key、令牌、完整请求头
- TypeScript：开启 `strict`；与后端事件对应的类型集中放在 `desktop/src/api/types.ts`

## 文档约定

- 教程章节统一结构：本章目标 → 设计 → 跟着写 → 前端改动 → 验证 → 常见问题 → 小结
- 改动了某一章涉及的代码时，同步更新对应的章节
- 代码块标注语言（`java`、`xml`、`rust`、`ts`、`bash`）
- 引用外部资料请用自己的话重写并附原始链接，不要大段复制

## 行为准则

参与本项目即表示你同意遵守 [行为准则](CODE_OF_CONDUCT.md)。
