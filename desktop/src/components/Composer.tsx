import { useEffect, useRef, useState } from "react";
import type { ModelsOverview } from "../api/models";
import { useCurrentSession } from "../state/sessions";
import { latestContext, totalTokens } from "../state/trace";
import { EffortPicker } from "./EffortPicker";
import { Icon } from "./Icon";
import { ModelPicker } from "./ModelPicker";

/**
 * 底部输入框。上面是多行文本框（Enter 发送，Shift+Enter 换行）；
 * 下面一排：推理强度、模型选择、上下文用量、发送 / 停止。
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
  onStop: () => void;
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
        placeholder="给智能体发送消息（Enter 发送，Shift+Enter 换行）"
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
        <ContextRing />
        {busy ? (
          <button type="button" className="send-btn stop" onClick={onStop} title="停止">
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

/** 模型的上下文窗口。OpenAI 兼容接口没有标准的查询方式，后端对所有模型统一按 128K 估算 */
const CONTEXT_WINDOW = 128_000;

/** 上下文用量圆环：最近一次调用模型时，上下文占了窗口的多少（估算值） */
function ContextRing() {
  const { entries } = useCurrentSession();
  const context = latestContext(entries);
  const used = context ? totalTokens(context) : 0;
  const ratio = Math.min(1, used / CONTEXT_WINDOW);
  const percent = (ratio * 100).toFixed(1);
  const r = 8;
  const c = 2 * Math.PI * r;
  return (
    <span className="ctx-ring" data-tip={`${percent}% · ${used.toLocaleString()} / ${CONTEXT_WINDOW / 1000}K 上下文已使用`}>
      <svg width="22" height="22" viewBox="0 0 22 22" aria-label={`上下文已使用 ${percent}%`}>
        <circle cx="11" cy="11" r={r} className="track" />
        <circle cx="11" cy="11" r={r} className={`bar${ratio > 0.8 ? " high" : ""}`} strokeDasharray={`${c * ratio} ${c}`} transform="rotate(-90 11 11)" />
      </svg>
    </span>
  );
}
