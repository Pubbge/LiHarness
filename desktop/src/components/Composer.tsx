import { useEffect, useRef, useState } from "react";
import { deleteAttachment, uploadAttachments } from "../api/client";
import type { ModelsOverview } from "../api/models";
import { useCurrentSession } from "../state/sessions";
import { latestContext, totalTokens } from "../state/trace";
import { AgentPicker } from "./AgentPicker";
import { EffortPicker } from "./EffortPicker";
import { Icon } from "./Icon";
import { ModelPicker } from "./ModelPicker";
import { MAX_ATTACHMENT_BYTES, MAX_ATTACHMENTS, canSend, fileBadge, formatSize, type PendingAttachment } from "./attachments";

/**
 * 底部输入框。上面是待发送的附件和多行文本框（Enter 发送，Shift+Enter 换行）；
 * 下面一排：添加附件、推理强度、模型选择、上下文用量、发送 / 停止。
 *
 * 附件选好就立即上传（点回形针、拖进输入框、粘贴都可以），发送时只带上附件 id。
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
  onSend: (text: string, attachments: string[]) => void;
  onStop: () => void;
  onModelsChange: (o: ModelsOverview) => void;
  onSelectModel: (model: string) => void;
  onOpenSettings: () => void;
}) {
  const [text, setText] = useState("");
  const [pending, setPending] = useState<PendingAttachment[]>([]);
  const [dragging, setDragging] = useState(false);
  const ref = useRef<HTMLTextAreaElement>(null);
  const fileInput = useRef<HTMLInputElement>(null);

  // 高度跟着内容变，最多 8 行左右
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    el.style.height = "auto";
    el.style.height = Math.min(el.scrollHeight, 200) + "px";
  }, [text]);

  function submit() {
    if (busy || !canSend(text, pending)) return;
    const ids = pending.filter((p) => p.status === "ready" && p.id).map((p) => p.id!);
    setText("");
    setPending([]);
    onSend(text.trim(), ids);
  }

  function addFiles(files: File[]) {
    if (files.length === 0) return;
    const room = MAX_ATTACHMENTS - pending.length;
    const accepted = files.slice(0, Math.max(0, room));
    const items: PendingAttachment[] = accepted.map((f, i) => ({
      key: `${Date.now()}-${i}-${f.name}`,
      name: f.name,
      size: f.size,
      status: f.size > MAX_ATTACHMENT_BYTES ? "error" : "uploading",
      error: f.size > MAX_ATTACHMENT_BYTES ? `超过 ${formatSize(MAX_ATTACHMENT_BYTES)}` : undefined,
    }));
    if (files.length > accepted.length) {
      items.push({ key: `${Date.now()}-limit`, name: `另外 ${files.length - accepted.length} 个文件`, size: 0, status: "error", error: `一条消息最多 ${MAX_ATTACHMENTS} 个附件` });
    }
    setPending((list) => [...list, ...items]);
    // 每个文件单独上传：一个失败不影响其他的，也能分别显示进度
    accepted.forEach((file, i) => {
      const item = items[i];
      if (item.status !== "uploading") return;
      uploadAttachments([file])
        .then(([saved]) => setPending((list) => list.map((p) => (p.key === item.key ? { ...p, status: "ready", id: saved.id } : p))))
        .catch((e: unknown) =>
          setPending((list) => list.map((p) => (p.key === item.key ? { ...p, status: "error", error: e instanceof Error ? e.message : String(e) } : p))),
        );
    });
  }

  function removeAttachment(item: PendingAttachment) {
    setPending((list) => list.filter((p) => p.key !== item.key));
    if (item.id) void deleteAttachment(item.id).catch(() => undefined);
  }

  return (
    <div
      className={`composer${dragging ? " dragging" : ""}`}
      onDragOver={(e) => {
        if (!e.dataTransfer.types.includes("Files")) return;
        e.preventDefault();
        setDragging(true);
      }}
      onDragLeave={(e) => {
        if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDragging(false);
      }}
      onDrop={(e) => {
        if (e.dataTransfer.files.length === 0) return;
        e.preventDefault();
        setDragging(false);
        addFiles(Array.from(e.dataTransfer.files));
      }}
    >
      {pending.length > 0 && (
        <div className="attach-list">
          {pending.map((p) => (
            <div key={p.key} className={`attach-chip ${p.status}`} title={p.error ?? p.name}>
              <span className="attach-badge">{fileBadge(p.name)}</span>
              <span className="attach-name">{p.name}</span>
              <span className="attach-meta">{p.status === "uploading" ? "上传中…" : p.status === "error" ? p.error : formatSize(p.size)}</span>
              <button type="button" className="attach-remove" title="移除" onClick={() => removeAttachment(p)}>
                <Icon name="x" size={12} />
              </button>
            </div>
          ))}
        </div>
      )}
      <textarea
        ref={ref}
        rows={1}
        value={text}
        placeholder="给智能体发送消息（Enter 发送，Shift+Enter 换行，可以拖入或粘贴文件）"
        autoFocus
        onChange={(e) => setText(e.target.value)}
        onPaste={(e) => {
          const files = Array.from(e.clipboardData.files);
          if (files.length > 0) {
            e.preventDefault();
            addFiles(files);
          }
        }}
        onKeyDown={(e) => {
          // isComposing：中文输入法正在选字时按的 Enter 不算发送
          if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) {
            e.preventDefault();
            submit();
          }
        }}
      />
      <div className="composer-bar">
        <button type="button" className="icon-btn attach-btn" title="添加附件" onClick={() => fileInput.current?.click()}>
          <Icon name="paperclip" size={16} />
        </button>
        <input
          ref={fileInput}
          type="file"
          multiple
          hidden
          onChange={(e) => {
            const files = Array.from(e.target.files ?? []);
            e.target.value = ""; // 允许再次选择同一个文件
            addFiles(files);
          }}
        />
        <AgentPicker />
        <div className="grow" />
        <EffortPicker overview={models} onChange={onModelsChange} />
        <ModelPicker overview={models} onSelect={onSelectModel} onOpenSettings={onOpenSettings} />
        <ContextRing />
        {busy ? (
          <button type="button" className="send-btn stop" onClick={onStop} title="停止">
            <Icon name="stop" size={14} />
          </button>
        ) : (
          <button type="button" className="send-btn" onClick={submit} disabled={!canSend(text, pending)} title="发送">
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
