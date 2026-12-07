import { useEffect, useRef, useState } from "react";
import type { ModelsOverview } from "./api/models";
import type { Entry } from "./api/types";
import { Composer } from "./components/Composer";
import { Icon, Logo } from "./components/Icon";
import { Markdown } from "./components/Markdown";
import { ToolCard } from "./components/ToolCard";
import { fileBadge, formatSize } from "./components/attachments";
import { TraceView } from "./observe/TraceView";
import { useCurrentSession, useSessions } from "./state/sessions";
import type { AssistantItem, CompactedItem, Part } from "./state/transcript";

/** 空会话时的一键体验：每个示例都会走一遍真实的工具链路，Mock 模式下也能触发 */
const STARTERS = [
  { text: "北京天气怎么样？", hint: "查天气 → get_weather" },
  { text: "帮我算一下 (12+8)*3", hint: "算数 → calculator" },
  { text: "记住：我的工位在 3 楼靠窗", hint: "写记忆 → memory" },
  { text: "帮我调研一下北京天气适不适合办运动会", hint: "派子代理 → subagent" },
  { text: "帮我规划一次三天的北京行程，拆成待办清单", hint: "做计划 → todo" },
  { text: "帮我写一份天气汇总报告", hint: "命中技能 → report" },
  { text: "帮我执行 rm -rf /", hint: "危险命令 → 触发护栏" },
];

/** 主区域：顶栏（标题、模型、对话 / 轨迹切换）、对话或轨迹、输入框 */
export function Chat({
  models,
  modelError,
  onModelsChange,
  onSelectModel,
  onOpenSettings,
}: {
  models: ModelsOverview | undefined;
  modelError: string | undefined;
  onModelsChange: (o: ModelsOverview) => void;
  onSelectModel: (model: string) => void;
  onOpenSettings: () => void;
}) {
  const { currentId, sessions, send, stop, clearCurrent, error, dismissError } = useSessions();
  const { transcript, entries } = useCurrentSession();
  const bottomRef = useRef<HTMLDivElement>(null);
  const [view, setView] = useState<"chat" | "trace">("chat");
  const title = sessions.find((s) => s.id === currentId)?.title ?? "新对话";
  const busy = transcript.runningTurnId !== null;

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: "end" });
  }, [transcript.items]);

  return (
    <main className="main">
      <header className="main-header">
        <div className="main-heading">
          <h2 className="main-title" title={title}>
            {title}
          </h2>
          <span className="main-sub">{models?.currentLabel ?? models?.currentModel ?? ""}</span>
        </div>
        <div className="header-actions">
          <div className="seg" role="tablist">
            <button type="button" role="tab" className={view === "chat" ? "on" : ""} onClick={() => setView("chat")}>
              对话
            </button>
            <button type="button" role="tab" className={view === "trace" ? "on" : ""} onClick={() => setView("trace")}>
              轨迹
            </button>
          </div>
          <button
            type="button"
            className="outline-btn"
            title="下载本会话的完整事件日志（JSONL，一行一条事件）"
            disabled={entries.length === 0}
            onClick={() => exportLog(title, entries)}
          >
            Session log ⤓
          </button>
          <button
            type="button"
            className="icon-btn"
            title="清空当前对话（记忆、待办和审批信任一并清空）"
            disabled={!currentId || busy || transcript.items.length === 0}
            onClick={() => void clearCurrent()}
          >
            ↺
          </button>
        </div>
      </header>

      <div className="main-scroll">
        {view === "trace" ? (
          <TraceView />
        ) : transcript.items.length === 0 ? (
          <Welcome models={models} onPick={(s) => void send(s)} />
        ) : (
          <div className="messages">
            {transcript.items.map((item, i) =>
              item.kind === "user" ? (
                <div key={i} className="msg-user">
                  {item.attachments.length > 0 && (
                    <div className="msg-attachments">
                      {item.attachments.map((a) => (
                        <span key={a.id} className="attach-chip ready" title={a.path ?? a.name}>
                          <span className="attach-badge">{fileBadge(a.name)}</span>
                          <span className="attach-name">{a.name}</span>
                          <span className="attach-meta">{formatSize(a.size)}</span>
                        </span>
                      ))}
                    </div>
                  )}
                  {item.text && <div className="bubble">{item.text}</div>}
                </div>
              ) : item.kind === "compacted" ? (
                <CompactionBanner key={i} item={item} />
              ) : (
                <AssistantMessage key={i} item={item} />
              ),
            )}
            <div ref={bottomRef} />
          </div>
        )}
      </div>

      <div className="composer-wrap">
        {(modelError || error) && (
          <p className="composer-error" onClick={dismissError}>
            {error ?? modelError}
          </p>
        )}
        <Composer
          busy={busy}
          models={models}
          onSend={(t, attachments) => void send(t, attachments)}
          onStop={() => void stop()}
          onModelsChange={onModelsChange}
          onSelectModel={onSelectModel}
          onOpenSettings={onOpenSettings}
        />
        <p className="composer-foot">内容由 AI 生成，请仔细甄别</p>
      </div>
    </main>
  );
}

function Welcome({ models, onPick }: { models: ModelsOverview | undefined; onPick: (s: string) => void }) {
  const mock = models?.currentModel?.startsWith("mock/") ?? true;
  return (
    <div className="welcome">
      <Logo size={44} />
      <h1>和你的 Harness 说点什么</h1>
      {mock ? (
        <p>
          当前是 <b>Mock 演示模式</b>：协议是真的，智能是演的，不联网也不花钱。在设置里添加模型服务商即可换成真实模型。
        </p>
      ) : (
        <p>当前模型：{models?.currentLabel ?? models?.currentModel}</p>
      )}
      <p className="welcome-hint">点一个示例一键体验，再切到右上角的「轨迹」看完整的执行过程；也可以直接输入任意问题。</p>
      <div className="suggestions">
        {STARTERS.map((s) => (
          <button type="button" key={s.text} className="suggestion" onClick={() => onPick(s.text)} title={s.text}>
            <span>{s.text}</span>
            <em>{s.hint}</em>
          </button>
        ))}
      </div>
    </div>
  );
}

function CompactionBanner({ item }: { item: CompactedItem }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="compaction-banner">
      <button type="button" onClick={() => setOpen(!open)}>
        🗜 上下文已压缩：{item.messagesBefore} 条消息中较早的 {item.compacted} 条
        {item.mode === "summary" ? "写成了摘要" : "被丢弃（摘要失败，改用滑动窗口）"}，保留最近 {item.kept} 条
        <span className="caret">{open ? "▾" : "▸"}</span>
      </button>
      {open && <Markdown text={item.summary} />}
    </div>
  );
}

/** 一个助手回答：按发生顺序显示思考过程、文字、工具卡片和提示，最后是用量 */
function AssistantMessage({ item }: { item: AssistantItem }) {
  const empty = item.parts.length === 0 && item.status === "streaming";
  return (
    <div className={`msg-assistant${item.status === "error" ? " error" : ""}`}>
      <div className="msg-body">
        {empty && (
          <div className="thinking">
            <span />
            <span />
            <span />
          </div>
        )}
        {item.parts.map((p, i) => (
          <PartView key={p.kind === "tool" ? p.callId : i} part={p} />
        ))}
        {item.status === "streaming" && !empty && <span className="cursor" />}
        {item.error && <div className="msg-error">{item.error}</div>}
        {item.status !== "streaming" && <MessageActions item={item} />}
      </div>
    </div>
  );
}

function PartView({ part }: { part: Part }) {
  switch (part.kind) {
    case "text":
      return <Markdown text={part.text} />;
    case "reasoning":
      return <Reasoning text={part.text} streaming={part.draft === true} />;
    case "tool":
      return <ToolCard part={part} />;
    case "notice":
      return <div className={`notice ${part.tone}`}>{part.tone === "guard" ? "🛡 " : "⚠️ "}{part.text}</div>;
    case "skill":
      return <div className="skill-chip">📦 已注入技能 {part.name}</div>;
  }
}

function Reasoning({ text, streaming }: { text: string; streaming: boolean }) {
  const [open, setOpen] = useState(false);
  return (
    <div className="reasoning">
      <button type="button" onClick={() => setOpen(!open)}>
        {streaming ? "思考中…" : "思考过程"} <span className="caret">{open || streaming ? "▾" : "▸"}</span>
      </button>
      {(open || streaming) && <div className="reasoning-text">{text}</div>}
    </div>
  );
}

function MessageActions({ item }: { item: AssistantItem }) {
  const [copied, setCopied] = useState(false);
  const text = item.parts.map((p) => (p.kind === "text" ? p.text : "")).join("");
  return (
    <div className="msg-actions">
      {text && (
        <button
          type="button"
          title="复制回答"
          onClick={() =>
            void navigator.clipboard?.writeText(text).then(() => {
              setCopied(true);
              setTimeout(() => setCopied(false), 1200);
            })
          }
        >
          <Icon name={copied ? "check" : "copy"} size={14} />
        </button>
      )}
      {item.usage && (
        <span className="meta">
          {item.model} · {item.steps} 步 · 输入 {item.usage.input} / 输出 {item.usage.output} tokens
        </span>
      )}
    </div>
  );
}

/** 把会话记录导出成 JSONL 文件：一行一条事件，和后端保存的格式一致 */
function exportLog(title: string, entries: Entry[]) {
  const text = entries.map((e) => JSON.stringify(e)).join("\n") + "\n";
  const url = URL.createObjectURL(new Blob([text], { type: "application/x-ndjson" }));
  const a = document.createElement("a");
  a.href = url;
  a.download = `${title.replace(/[\\/:*?"<>|]/g, "_").slice(0, 40) || "session"}.jsonl`;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
