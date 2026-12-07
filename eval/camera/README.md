# Camera 评测集

一道题一个目录，用来衡量 camera Agent 定位根因的准确率，也是每次修改检测器、规则之后的回归检查。

```
cases/<题目 id>/
├── logs/          原始日志：logcat、dmesg、tombstone、bugreport.zip……（可以多个）
├── question.md    现象描述，就是提 bug 时写的那段
└── answer.yaml    标准答案
```

```yaml
# answer.yaml
category: csi_rx                       # 问题类型，取值见 Category.java
module: kernel/cam_isp/ife_csid        # 根因所在模块（目录前缀）
cause: csi_lane_overflow               # 根因分类，取值见 Cause.java
root_cause: 一句话写清楚真实根因         # 给人看
key_evidence:                          # 能证明根因的日志（正则）
  - "LANE1_FIFO_OVERFLOW"
```

## 打分

全部由代码判定（`Scorer.java`）：

| 指标 | 判定 |
|---|---|
| 类型命中 | category 相同 |
| 模块命中 | 回答的模块和答案互为目录前缀 |
| 根因 Top-1 / Top-3 | cause 是回答的第一个 / 在前三个里 |
| 关键证据命中 | 回答引用的证据里至少一行匹配 key_evidence |

## 运行

```bash
# 用仓库里的样例题
./mvnw -q -pl backend/liharness-plugins -am test -Dtest=CameraEvalTest -Dsurefire.failIfNoSpecifiedTests=false

# 用自己的题目
./mvnw -q -pl backend/liharness-plugins -am test -Dtest=CameraEvalTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dcamera.eval.cases=/path/to/cases
```

输出一张成绩单和答错的题目清单。

## 现在这 13 道题是什么

**按公开资料构造的样例，不是真实 bug。** 日志行的写法取自开源的 Qualcomm camera-kernel 驱动、CamX/CHI 的日志格式和 AOSP cameraserver 的报错，现象和根因是编的。检测器就是照着这些写法写的，所以在这里拿满分不说明任何问题，它们的作用是：

- 演示题目格式；
- 防止改代码把已有能力改坏（`CameraEvalTest` 要求类型和 Top-3 不低于 70%）。

真实准确率要用部门的历史 bug 来衡量：从 JIRA 挑已关闭、根因明确、日志还在的 bug，按上面的格式整理，先做 50 道，各类型都要有。日志里的敏感信息先脱敏。
