import { useEffect, useRef, useState } from "react";
import type { ModelsOverview } from "../api/models";
import { plannedHint } from "../features";
import { useSessions } from "../state/sessions";
import { EffortPicker } from "./EffortPicker";
import { Icon } from "./Icon";
import { ModelPicker } from "./ModelPicker";

/**
 * 底部输入框。上面是多行文本框（Enter 发送，Shift+Enter 换行）；
 * 下面一排：上下文统计、推理强度、模型选择、发送 / 停止。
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
  const panels = useSessions((s) => s.panels);
  const messages = panels.compaction?.messages ?? 0;
  const tools = panels.tools?.filter((t) => t.enabled).length ?? 0;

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
        <button type="button" className="icon-btn round" title={plannedHint("attachments")} disabled>
          <Icon name="paperclip" size={16} />
        </button>
        <span className="composer-meta" title="当前会话发给模型的消息数，以及可用的工具数">
          上下文 <b>{messages}</b> 条 · 工具 <b>{tools}</b> 个
        </span>
        <div className="grow" />
        <EffortPicker overview={models} onChange={onModelsChange} />
        <ModelPicker overview={models} onSelect={onSelectModel} onOpenSettings={onOpenSettings} />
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
