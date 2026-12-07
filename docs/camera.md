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

## 怎么扩展

- **新的日志写法**：在 `SignalRules` 加一条规则，在 `Signals` 加信号名。
- **新的问题类型**：在 `Cause` 加一项（写清楚模块和确认步骤），写一个 `Detector`，加到 `Detectors.builtin()`；其他插件也可以注册到 `CameraPlugin.DETECTOR` 扩展点。
- **每次改完**：跑评测集（见 [eval/camera](../eval/camera/README.md)），分数不能掉。

## 已知的限制

- logcat 和 dmesg 的时间基准不同（墙上时间和开机时间），目前不做对齐，跨两者的先后只按“谁的错误更具体”判断。
- 只认识开源 camera-kernel 驱动、CamX/CHI 和 cameraserver 的常见写法，各项目自定义的日志需要补规则。
- 评测集里现在是构造的样例题，真实准确率要用部门的历史 bug 衡量。
