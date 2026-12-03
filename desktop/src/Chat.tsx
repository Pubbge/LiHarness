import { useEffect, useRef, useState } from "react";
import { cancelTurn, chat } from "./api/client";
import type { ModelsOverview } from "./api/models";
import type { ChatEvent, ChatLine, TokenUsage } from "./api/types";
import { Composer } from "./components/Composer";
import { Icon, Logo } from "./components/Icon";
import { Markdown } from "./components/Markdown";

/** 界面上的一条消息。streaming：模型还在输出；notice：回答被截断、已停止等提示；error：这次调用失败的原因 */
type Item = {
  role: "user" | "assistant";
  turnId?: string;
  text: string;
  reasoning?: string;
  streaming?: boolean;
  notice?: string;
  error?: string;
  model?: string;
  usage?: TokenUsage;
};

/** 主区域：对话和输入框。对话只保存在前端，每次把完整的历史发给后端 */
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
  const [items, setItems] = useState<Item[]>([]);
  const bottomRef = useRef<HTMLDivElement>(null);
  const busy = items.some((i) => i.streaming);
  const runningTurn = items.find((i) => i.streaming)?.turnId;

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: "end" });
  }, [items]);

  /** 修改最后一条（正在输出的助手消息） */
  function updateLast(change: (item: Item) => Item) {
    setItems((prev) => [...prev.slice(0, -1), change(prev[prev.length - 1])]);
  }

  function apply(e: ChatEvent) {
    switch (e.type) {
      case "started":
        return updateLast((i) => ({ ...i, turnId: e.turnId, model: e.model }));
      case "delta":
        return updateLast((i) => ({ ...i, text: i.text + e.text }));
      case "reasoning":
        return updateLast((i) => ({ ...i, reasoning: (i.reasoning ?? "") + e.text }));
      case "done":
        return updateLast((i) => ({
          ...i,
          streaming: false,
          model: e.model,
          usage: e.usage,
          notice: e.finishReason === "MAX_TOKENS" ? "回答达到输出长度上限被截断了" : undefined,
        }));
      case "cancelled":
        return updateLast((i) => ({ ...i, streaming: false, notice: "已停止" }));
      case "error":
        return updateLast((i) => ({ ...i, streaming: false, error: e.retryable ? `${e.message}（可以稍后重试）` : e.message }));
    }
  }

  async function send(text: string) {
    // 失败的回答不发给模型；停止的回答只保留已经输出的部分
    const history: ChatLine[] = items.filter((i) => !i.error && (i.role === "user" || i.text)).map((i) => ({ role: i.role, text: i.text }));
    history.push({ role: "user", text });
    setItems((prev) => [...prev, { role: "user", text }, { role: "assistant", text: "", streaming: true }]);
    try {
      await chat(history, apply);
      // 流意外结束、没有收到 done 时也要结束输出状态
      updateLast((i) => (i.streaming ? { ...i, streaming: false, error: i.error ?? "连接意外断开" } : i));
    } catch (e) {
      updateLast((i) => ({ ...i, streaming: false, error: e instanceof Error ? e.message : String(e) }));
    }
  }

  return (
    <main className="main">
      <header className="main-header">
        <h2 className="main-title">新对话</h2>
        <button type="button" className="icon-btn" title="设置" onClick={onOpenSettings}>
          <Icon name="gear" size={16} />
        </button>
      </header>

      <div className="main-scroll">
        {items.length === 0 ? (
          <div className="welcome">
            <Logo size={44} />
            <h1>和你的 Harness 说点什么</h1>
            {models?.currentModel?.startsWith("mock/") ?? true ? (
              <p>当前是 <b>Mock 演示模式</b>，不联网也不花钱。在设置里添加模型服务商即可换成真实模型。</p>
            ) : (
              <p>当前模型：{models?.currentLabel ?? models?.currentModel}</p>
            )}
          </div>
        ) : (
          <div className="messages">
            {items.map((item, i) =>
              item.role === "user" ? (
                <div key={i} className="msg-user">
                  <div className="bubble">{item.text}</div>
                </div>
              ) : (
                <AssistantMessage key={i} item={item} />
              ),
            )}
            <div ref={bottomRef} />
          </div>
        )}
      </div>

      <div className="composer-wrap">
        {(modelError || models?.problem) && <p className="composer-error">{modelError ?? models?.problem}</p>}
        <Composer
          busy={busy}
          models={models}
          onSend={(t) => void send(t)}
          onStop={runningTurn ? () => void cancelTurn(runningTurn) : undefined}
          onModelsChange={onModelsChange}
          onSelectModel={onSelectModel}
          onOpenSettings={onOpenSettings}
        />
        <p className="composer-foot">内容由 AI 生成，请仔细甄别</p>
      </div>
    </main>
  );
}

function AssistantMessage({ item }: { item: Item }) {
  const empty = item.streaming && !item.text && !item.reasoning;
  return (
    <div className={`msg-assistant${item.error ? " error" : ""}`}>
      <div className="avatar">
        <Logo size={26} />
      </div>
      <div className="msg-body">
        {empty && (
          <div className="thinking">
            <span />
            <span />
            <span />
          </div>
        )}
        {item.reasoning && <Reasoning text={item.reasoning} streaming={item.streaming === true && !item.text} />}
        {item.text && <Markdown text={item.text} />}
        {item.streaming && !empty && <span className="cursor" />}
        {item.notice && <div className="notice warn">⚠️ {item.notice}</div>}
        {item.error && <div className="msg-error">{item.error}</div>}
        {item.usage && (
          <div className="msg-actions">
            <span className="meta">
              {item.model} · 输入 {item.usage.input} / 输出 {item.usage.output} tokens
            </span>
          </div>
        )}
      </div>
    </div>
  );
}

/** 思考过程：输出时展开，结束后折叠，点击可以展开 */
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
