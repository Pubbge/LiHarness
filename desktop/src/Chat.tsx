import { useEffect, useRef, useState } from "react";
import { chat } from "./api/client";
import type { ChatLine, TokenUsage } from "./api/types";
import { Composer } from "./components/Composer";
import { Logo } from "./components/Icon";
import { Markdown } from "./components/Markdown";

/** 界面上的一条消息。pending：正在等模型回答；error：这次调用失败的原因 */
type Item = { role: "user" | "assistant"; text: string; pending?: boolean; error?: string; usage?: TokenUsage };

/** 主区域：对话和输入框。对话只保存在前端，每次把完整的历史发给后端 */
export function Chat() {
  const [items, setItems] = useState<Item[]>([]);
  const bottomRef = useRef<HTMLDivElement>(null);
  const busy = items.some((i) => i.pending);

  useEffect(() => {
    bottomRef.current?.scrollIntoView({ block: "end" });
  }, [items]);

  async function send(text: string) {
    // 失败的回答不发给模型
    const history: ChatLine[] = items.filter((i) => !i.error).map((i) => ({ role: i.role, text: i.text }));
    history.push({ role: "user", text });
    setItems((prev) => [...prev, { role: "user", text }, { role: "assistant", text: "", pending: true }]);
    let reply: Item;
    try {
      const r = await chat(history);
      reply = { role: "assistant", text: r.text, usage: r.usage };
    } catch (e) {
      reply = { role: "assistant", text: "", error: e instanceof Error ? e.message : String(e) };
    }
    setItems((prev) => [...prev.slice(0, -1), reply]);
  }

  return (
    <main className="main">
      <header className="main-header">
        <h2 className="main-title">新对话</h2>
      </header>

      <div className="main-scroll">
        {items.length === 0 ? (
          <div className="welcome">
            <Logo size={44} />
            <h1>和你的 Harness 说点什么</h1>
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
        <Composer busy={busy} onSend={(t) => void send(t)} />
        <p className="composer-foot">内容由 AI 生成，请仔细甄别</p>
      </div>
    </main>
  );
}

function AssistantMessage({ item }: { item: Item }) {
  return (
    <div className={`msg-assistant${item.error ? " error" : ""}`}>
      <div className="avatar">
        <Logo size={26} />
      </div>
      <div className="msg-body">
        {item.pending && (
          <div className="thinking">
            <span />
            <span />
            <span />
          </div>
        )}
        {item.text && <Markdown text={item.text} />}
        {item.error && <div className="msg-error">{item.error}</div>}
        {item.usage && (
          <div className="msg-actions">
            <span className="meta">
              输入 {item.usage.input} / 输出 {item.usage.output} tokens
            </span>
          </div>
        )}
      </div>
    </div>
  );
}
