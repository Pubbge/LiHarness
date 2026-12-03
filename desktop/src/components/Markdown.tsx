import { useState } from "react";
import { Icon } from "./Icon";

/**
 * 简化版 Markdown：只处理最常用的三样——代码块、行内代码、加粗。
 * 其余文字原样显示（保留换行）。以后需要表格、列表等完整渲染时，再换成 markdown 库。
 */
export function Markdown({ text }: { text: string }) {
  return (
    <div className="md">
      {splitFences(text).map((b, i) =>
        b.kind === "code" ? <CodeBlock key={i} lang={b.lang} code={b.text} /> : <p key={i}>{inline(b.text)}</p>,
      )}
    </div>
  );
}

type Block = { kind: "text"; text: string } | { kind: "code"; lang: string; text: string };

/** 按 ``` 切成文字段和代码段。流式输出时代码块可能还没闭合，没闭合的部分也当代码显示 */
export function splitFences(text: string): Block[] {
  const blocks: Block[] = [];
  const re = /```([^\n`]*)\n?([\s\S]*?)(```|$)/g;
  let last = 0;
  for (let m; (m = re.exec(text)); ) {
    if (m.index > last) pushText(blocks, text.slice(last, m.index));
    blocks.push({ kind: "code", lang: m[1].trim(), text: m[2].replace(/\n$/, "") });
    last = re.lastIndex;
    if (m[0].length === 0) break;
  }
  if (last < text.length) pushText(blocks, text.slice(last));
  return blocks;
}

function pushText(blocks: Block[], t: string) {
  const trimmed = t.replace(/^\n+|\n+$/g, "");
  if (trimmed) blocks.push({ kind: "text", text: trimmed });
}

/** 行内：`code` 和 **加粗** */
function inline(text: string) {
  return text.split(/(`[^`\n]+`|\*\*[^*\n]+\*\*)/g).map((s, i) => {
    if (s.startsWith("`") && s.endsWith("`") && s.length > 2) return <code key={i}>{s.slice(1, -1)}</code>;
    if (s.startsWith("**") && s.endsWith("**") && s.length > 4) return <strong key={i}>{s.slice(2, -2)}</strong>;
    return s;
  });
}

function CodeBlock({ lang, code }: { lang: string; code: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="code-block">
      <div className="code-head">
        <span>{lang || "text"}</span>
        <button
          type="button"
          onClick={() => {
            void navigator.clipboard?.writeText(code).then(() => {
              setCopied(true);
              setTimeout(() => setCopied(false), 1200);
            });
          }}
        >
          <Icon name={copied ? "check" : "copy"} size={13} /> {copied ? "已复制" : "复制"}
        </button>
      </div>
      <pre>
        <code>{code}</code>
      </pre>
    </div>
  );
}
