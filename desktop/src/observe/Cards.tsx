/**
 * 观测卡片：执行时序、上下文构成、压缩、护栏、工具、记忆、待办、技能。
 * 轨迹视图和设置页共用。数据来自会话记录推导的 Trace，或后端观测接口返回的 Panels。
 */
import { useEffect, useRef, useState } from "react";
import { setToolEnabled } from "../api/client";
import type { ContextUsage, Panels } from "../api/types";
import { formatTokens, totalTokens, type Trace } from "../state/trace";
import { exportSvg, SequenceDiagram } from "./SequenceDiagram";
import "./observe.css";

export function SequenceCard({ trace }: { trace: Trace }) {
  const [box, width] = useElementWidth();
  const svg = useRef<SVGSVGElement>(null);
  const [full, setFull] = useState(false);
  const [notice, setNotice] = useState<string>();

  if (trace.steps.length === 0) {
    return <p className="obs-empty">发送一句话，这里会实时画出执行动线：用户 → 守卫 → 组装上下文 → 模型 ⇄ 工具 → 回答</p>;
  }

  function download() {
    if (!svg.current) return;
    const text = exportSvg(svg.current);
    const url = URL.createObjectURL(new Blob([text], { type: "image/svg+xml" }));
    const a = document.createElement("a");
    a.href = url;
    a.download = "liharness-sequence.svg";
    a.click();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    void navigator.clipboard?.writeText(text).then(() => setNotice("SVG 已下载，并复制到剪贴板"));
  }

  return (
    <>
      <div className="seq-tools">
        <button type="button" title="全屏查看" onClick={() => setFull(true)}>
          ⤢
        </button>
        <button type="button" title="导出 SVG" onClick={download}>
          ⤓
        </button>
      </div>
      <div className="seq-box" ref={box}>
        {width > 0 && <SequenceDiagram ref={svg} trace={trace} width={width} />}
      </div>
      <div className="seq-legend">
        <span className="call">调用</span>
        <span className="return">回传 / 观察</span>
        <span className="block">守卫拦截</span>
      </div>
      <p className="obs-meta">
        模型调用 {trace.loops} 次 · 工具 {trace.tools} 次
        {trace.durationMs !== null && ` · 用时 ${(trace.durationMs / 1000).toFixed(1)} 秒`}
        {trace.running && " · 进行中"}
      </p>
      {notice && <p className="obs-meta">{notice}</p>}
      {full && (
        <div className="seq-lightbox" onClick={() => setFull(false)}>
          <div className="seq-lightbox-body" onClick={(e) => e.stopPropagation()}>
            <div className="seq-lightbox-head">
              <span>执行时序（全屏）</span>
              <button type="button" onClick={() => setFull(false)}>
                关闭
              </button>
            </div>
            <SequenceDiagram trace={trace} width={Math.min(1100, window.innerWidth - 120)} />
          </div>
        </div>
      )}
    </>
  );
}

const CONTEXT_PARTS: { key: keyof ContextUsage; label: string }[] = [
  { key: "systemPrompt", label: "系统提示词" },
  { key: "tools", label: "工具定义" },
  { key: "user", label: "用户消息" },
  { key: "assistant", label: "助手消息" },
  { key: "toolResults", label: "工具结果" },
];

export function ContextCard({ context }: { context: ContextUsage | null }) {
  if (!context) return <p className="obs-empty">调用模型后，这里显示本次真正发给模型的上下文由哪些部分组成</p>;
  const total = totalTokens(context) || 1;
  return (
    <>
      <p className="ctx-total">
        共 <b>{formatTokens(totalTokens(context))}</b>（估算）
      </p>
      {CONTEXT_PARTS.map(({ key, label }) => {
        const part = context[key];
        const percent = Math.round((part.tokens * 100) / total);
        return (
          <div key={key} className="ctx-row">
            <span className="ctx-label">
              {label} <em>{part.count} 条</em>
            </span>
            <span className="ctx-bar">
              <i style={{ width: `${percent}%` }} className={`ctx-${key}`} />
            </span>
            <span className="ctx-num">
              {part.tokens} · {percent}%
            </span>
          </div>
        );
      })}
    </>
  );
}

export function CompactionCard({ data }: { data: Panels["compaction"] }) {
  if (!data) return <p className="obs-empty">压缩插件未启用</p>;
  const level = Math.min(100, Math.round((data.messages * 100) / data.threshold));
  return (
    <>
      <p className="obs-kv">
        超过 <b>{data.threshold}</b> 条消息时压缩，保留最近 <b>{data.keepRecent}</b> 条，其余由模型写成摘要（失败时直接丢弃）
      </p>
      <div className="water">
        <i style={{ width: `${level}%` }} className={level >= 100 ? "full" : ""} />
      </div>
      <p className="obs-meta">
        当前 {data.messages} / {data.threshold} 条消息
      </p>
      {data.last && (
        <p className="obs-meta">
          上次压缩：{data.last.messagesBefore} 条 → 摘要 + {data.last.kept} 条（{data.last.mode === "summary" ? "模型摘要" : "滑动窗口"}）
        </p>
      )}
    </>
  );
}

export function GuardrailsCard({ data }: { data: Panels["guardrails"] }) {
  if (!data) return <p className="obs-empty">护栏插件未启用：危险命令不会经过审批</p>;
  return (
    <>
      <p className="obs-kv">
        输入守卫：长度上限 <b>{data.maxInputLength}</b> 字，命中敏感词直接拦截，不调用模型
      </p>
      <div className="chips">
        {data.sensitiveWords.map((w) => (
          <span key={w} className="chip-s danger">
            {w}
          </span>
        ))}
      </div>
      <p className="obs-kv">工具守卫：被禁用的工具、含敏感词的命令一律拒绝</p>
      <p className="obs-kv">
        人工审批：白名单外的命令等待你批准，<b>{data.approvalTimeoutSeconds}</b> 秒未处理视为拒绝
      </p>
      {data.trusted && <p className="obs-meta warn">本对话已信任全部工具调用（清空对话后撤销）</p>}
    </>
  );
}

export function ToolsCard({ tools, onChange }: { tools: Panels["tools"]; onChange: () => Promise<void> }) {
  const [busy, setBusy] = useState<string>();
  if (!tools || tools.length === 0) return <p className="obs-empty">没有可用的工具</p>;
  async function toggle(name: string, enabled: boolean) {
    setBusy(name);
    try {
      await setToolEnabled(name, enabled);
      await onChange();
    } finally {
      setBusy(undefined);
    }
  }
  return (
    <>
      {tools.map((t) => (
        <label key={t.name} className={`tool-row${t.enabled ? "" : " off"}`} title={t.description}>
          <code>{t.name}</code>
          <input type="checkbox" checked={t.enabled} disabled={busy === t.name} onChange={(e) => void toggle(t.name, e.target.checked)} />
        </label>
      ))}
      <p className="obs-meta">关掉开关即禁用工具：是否允许由宿主的规则决定，与模型怎么说无关</p>
    </>
  );
}

export function MemoryCard({ memory }: { memory: Panels["memory"] }) {
  const items = Object.entries(memory ?? {});
  if (items.length === 0) return <p className="obs-empty">（空）说“记住……”试试</p>;
  return (
    <dl className="kv-list">
      {items.map(([k, v]) => (
        <div key={k}>
          <dt>{k}</dt>
          <dd>{v}</dd>
        </div>
      ))}
    </dl>
  );
}

export function TodoCard({ todos }: { todos: Panels["todo"] }) {
  if (!todos || todos.length === 0) return <p className="obs-empty">（无）多步任务时模型会在这里列计划</p>;
  return (
    <ol className="todo-list">
      {todos.map((t, i) => (
        <li key={i} className={t.done ? "done" : ""}>
          <span>{t.done ? "☑" : "☐"}</span> {t.text}
        </li>
      ))}
    </ol>
  );
}

export function SkillsCard({ skills }: { skills: Panels["skills"] }) {
  if (!skills || skills.length === 0) return <p className="obs-empty">没有技能。在插件数据目录的 skills/ 下放 SKILL.md</p>;
  return (
    <>
      {skills.map((s) => (
        <div key={s.name} className={`skill-row${s.active ? " active" : ""}`}>
          <b>{s.name}</b>
          {s.active && <span className="chip-s ok">本回合已注入</span>}
          <p>{s.description}</p>
          <p className="obs-meta">触发词：{s.triggers.join("、") || "（无）"}</p>
        </div>
      ))}
      <p className="obs-meta">清单常驻提示词，命中触发词时才注入全文</p>
    </>
  );
}

/** 元素的实时宽度。返回的回调 ref 在元素挂上时开始测量，元素出现得晚也没关系 */
export function useElementWidth(): [(el: HTMLElement | null) => void, number] {
  const [element, setElement] = useState<HTMLElement | null>(null);
  const [width, setWidth] = useState(0);
  useEffect(() => {
    if (!element) return;
    const observer = new ResizeObserver(() => setWidth(Math.floor(element.clientWidth)));
    observer.observe(element);
    setWidth(Math.floor(element.clientWidth));
    return () => observer.disconnect();
  }, [element]);
  return [setElement, width];
}
