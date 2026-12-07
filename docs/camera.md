# Camera 问题分析

`camera` 插件把 Qualcomm 平台的 camera 日志解析成领域模型，由代码完成定位，模型只负责在代码结论的基础上推理和表达。

## 四层

| 层 | 代码 | 做什么 |
|---|---|---|
| 领域模型 | `camera/model` | `CamEvent`（哪一层、哪个组件、哪个函数、什么信号、证据在哪一行）、`Tombstone`、`CameraLog`；问题类型 `Category`、根因分类 `Cause`（带模块和确认步骤） |
| 解析 | `camera/parse` | `LineParser` 识别 logcat（threadtime、Android Studio 导出）、内核日志（dmesg、journalctl、bugreport）的格式；`SignalRules` 把原文映射成信号；`TombstoneParser` 识别 crash；`CameraLogLoader` 处理文件、目录和 zip |
| 检测 | `camera/detect` | 每类问题一个检测器：sensor、MIPI 接收（CSIPHY/CSID）、无帧（SOF freeze）、ISP 与 SMMU、crash、请求与 buffer；`Diagnoser` 排主次：现象类结论在有根因候选时降权，置信度相近时先出现的排前面 |
| Agent | `camera/agent` | `camera` Agent 固定流程：收集日志 → 解析与检测 → 交给 `camera-analyst` 推理 → 代码核对证据（引用不存在的行会被删掉，第一根因没有证据时打回重做一次）→ 输出报告并存 `report.json` |

模型能用的工具都是领域查询：`camera_analyze`、`camera_findings`、`camera_timeline`、`camera_search`、`camera_context`。默认的通用助手也能用它们。

## HTML 报告

每次分析除了对话里的摘要，还会生成一份独立的 HTML 报告（单文件、样式内联，可以直接发给别人或打印），对话第一行是打开它的链接。报告保存在数据目录的 `plugins/camera/reports/` 下，不随分析缓存清理。

报告的原则是**每一个观点都附原始日志**：

- 结论、每个根因、每条检测器结论、每个 crash 下面，都贴出被引用日志行前后 8 行的原文（文件名、行号，被引用的行高亮），同一文件里相近的证据合并成一块；
- 每块下面可以展开前后 60 行的更大上下文；
- 模型给出的根因如果没有可核实的证据（引用的行不存在或没给），会用红色明确标出“仅供参考”；
- 相似历史案例附上当时的关键日志；附录里有日志文件清单和命中信号的事件时间线。

日志原文都由代码从文件中读取，不经过模型，所以证据不会被改写。

## 挑哪些日志文件

直接上传或写明路径的文件一律读取。给的是目录或压缩包时，按文件名挑（不区分大小写，`*` 匹配任意字符）：

| 种类 | 默认规则 |
|---|---|
| camera log | `cam_*`、`camera_*` |
| main log | `main_*`、`logcat*` |
| kernel log | `kernel*`、`kmsg*`、`last_kmsg*`、`dmesg*` |
| tombstone | `tombstone*` |
| bugreport | `bugreport*` |

一个都没匹配上时退回读取全部文本文件。`.gz` 会先解压；同一种类按文件名的自然顺序读（`main_log.2` 在 `main_log.10` 前面）。文件名只决定读不读，每一行仍按内容识别格式，所以 camera log 里混着内核日志也没关系。项目命名不同时在 `settings.yaml` 里改，只写要改的种类：

```yaml
plugins:
  camera:
    logFiles:
      kernel: [kernel_log*, kmsg*]
```

## 怎么用

输入框左下角把 Agent 切到 **camera**，上传日志（logcat、dmesg、tombstone 或 bugreport.zip，可以多个），写一句现象，发送。模型不可用时直接输出检测器的结论。

## 案例库

查清根因的 bug 存成案例，以后的分析会自动和它们比对，报告里多一节“相似历史案例”。

- **保存**：camera Agent 的报告底部有 analysis_id。到 **设置 → Camera 案例库**，填 analysis_id 点“读取”预填，改成确认后的根因、填修复链接和确认人，保存。错误特征由代码从这次分析生成；模型不能写案例库，只有人确认过的才入库。勾选“保存日志摘录”时只存 camera 相关的行，体积很小。
- **存哪里**：默认在数据目录的 `plugins/camera/cases/`。建议配置成部门共用的 git 仓库：

  ```yaml
  plugins:
    camera:
      caseDirectory: ~/camera-cases
  ```

  每个案例一个目录：`case.yaml`（案例卡）、`question.md`、`logs/`（摘录）。结构和评测题一致，带 logs/ 的案例可以直接当评测集跑。
- **怎么匹配**（`CaseMatcher`）：四项加权，某项两边都没有数据时不参与。

  | 项 | 权重 | 算法 |
  |---|---|---|
  | 信号重合 | 0.4 | 加权 Jaccard；超时、SOF freeze 等现象类信号权重 0.3 |
  | 首要错误 | 0.25 | 诊断第一的根因分类是否相同 |
  | 关键字段 | 0.2 | 两边都有的字段（sensor id、slave、CSID、lane、ISP 端口、crash 函数……）里取值一致的比例 |
  | 关键日志 | 0.15 | 去掉时间戳、地址、数字后，逐行找最相似的一行，求平均 |

  低于 0.5 不算相似，最多列 3 个；不一致的关键字段也会列出来（例如同是 crash 但栈顶函数不同），提醒可能不是同一个问题。
- **怎么衡量**：`CameraEval` 同时跑留一法——每道题当成新 bug、其余当案例库，看能不能把同一根因的案例排进前三，以及没有同类时会不会误匹配。权重按这个结果调。

## 怎么扩展

- **新的日志写法**：在 `SignalRules` 加一条规则，在 `Signals` 加信号名。
- **新的问题类型**：在 `Cause` 加一项（写清楚模块和确认步骤），写一个 `Detector`，加到 `Detectors.builtin()`；其他插件也可以注册到 `CameraPlugin.DETECTOR` 扩展点。
- **每次改完**：跑评测集（见 [eval/camera](../eval/camera/README.md)），分数不能掉。

## 已知的限制

- logcat 和 dmesg 的时间基准不同（墙上时间和开机时间），目前不做对齐，跨两者的先后只按“谁的错误更具体”判断。
- 只认识开源 camera-kernel 驱动、CamX/CHI 和 cameraserver 的常见写法，各项目自定义的日志需要补规则。
- 评测集里现在是构造的样例题，真实准确率要用部门的历史 bug 衡量。
