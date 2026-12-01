import { useEffect, useRef, useState } from "react";
import { Icon } from "./Icon";

/** 底部输入框：多行文本框（Enter 发送，Shift+Enter 换行），右下角是发送 / 停止按钮。 */
export function Composer({ busy, onSend, onStop }: { busy: boolean; onSend: (text: string) => void; onStop?: () => void }) {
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
        <div className="grow" />
        {busy ? (
          <button type="button" className="send-btn stop" onClick={onStop} disabled={!onStop} title="停止">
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
