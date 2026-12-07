import { useState } from "react";
import { openPath, openUrl } from "@tauri-apps/plugin-opener";
import { Icon } from "./Icon";

/**
 * 简化版 Markdown：只处理最常用的几样——代码块、行内代码、加粗、链接。
 * 链接指向本机文件（例如 camera Agent 生成的 HTML 报告）时用系统默认程序打开，指向网址时用浏览器打开。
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

const LINK = /^\[([^\]\n]+)\]\(([^)\n]+)\)$/;

/** 行内：`code`、**加粗**、[文字](链接) */
function inline(text: string) {
  return text.split(/(`[^`\n]+`|\*\*[^*\n]+\*\*|\[[^\]\n]+\]\([^)\n]+\))/g).map((s, i) => {
    if (s.startsWith("`") && s.endsWith("`") && s.length > 2) return <code key={i}>{s.slice(1, -1)}</code>;
    if (s.startsWith("**") && s.endsWith("**") && s.length > 4) return <strong key={i}>{s.slice(2, -2)}</strong>;
    const link = LINK.exec(s);
    if (link) return <Link key={i} label={link[1]} target={link[2].trim()} />;
    return s;
  });
}

/** 网址用浏览器打开，本机路径用系统默认程序打开（.html 即浏览器）。打不开时把路径复制到剪贴板 */
function Link({ label, target }: { label: string; target: string }) {
  const [note, setNote] = useState<string>();
  const isUrl = /^https?:\/\//i.test(target);
  return (
    <a
      href={isUrl ? target : "#"}
      className="md-link"
      title={target}
      onClick={(e) => {
        e.preventDefault();
        const open = isUrl ? openUrl(target) : openPath(target);
        open.catch(() => {
          void navigator.clipboard?.writeText(target);
          setNote("无法直接打开，路径已复制");
        });
      }}
    >
      {label}
      {note && <em className="md-link-note">（{note}）</em>}
    </a>
  );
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
