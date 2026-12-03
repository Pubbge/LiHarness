import { useEffect, useState } from "react";
import { decideApproval } from "../api/client";
import type { ApprovalState, ToolPart } from "../state/transcript";

const STATUS_TEXT: Record<ToolPart["status"], string> = {
  pending: "排队中",
  running: "运行中",
  waiting: "等待批准",
  ok: "完成",
  error: "失败",
  cancelled: "已取消",
};

/**
 * 一次工具调用的卡片：默认只显示一行摘要，点击展开参数和结果。
 * 需要人工审批时卡片自动展开，显示原因、倒计时和批准 / 拒绝按钮。
 */
export function ToolCard({ part }: { part: ToolPart }) {
  const [open, setOpen] = useState(false);
  const waiting = part.approval?.status === "pending";
  const busy = part.status === "running" || part.status === "pending";
  return (
    <div className={`tool-card ${part.status}`}>
      <button type="button" className="tool-head" onClick={() => setOpen(!open)}>
        <span className="tool-icon">{busy ? "⏳" : waiting ? "✋" : open ? "▾" : "▸"}</span>
        <code className="tool-name">{part.name}</code>
        <span className="tool-summary">{summarizeArgs(part.args)}</span>
        <span className="tool-status">
          {STATUS_TEXT[part.status]}
          {part.durationMs !== undefined && ` · ${part.durationMs}ms`}
        </span>
      </button>
      {part.status === "running" && part.progress && <div className="tool-progress">{part.progress}</div>}
      {part.approval && <Approval approval={part.approval} args={part.args} />}
      {open && (
        <div className="tool-body">
          <div className="tool-label">参数</div>
          <pre>{prettyJson(part.args)}</pre>
          {part.result !== undefined && (
            <>
              <div className="tool-label">结果</div>
              <pre>{part.result}</pre>
            </>
          )}
        </div>
      )}
    </div>
  );
}

/** 审批卡片。按钮点下去之后等后端的 ApprovalResolved 记录回来再更新状态，不在本地假设结果 */
function Approval({ approval, args }: { approval: ApprovalState; args: string }) {
  const remaining = useCountdown(approval.requestedAt + approval.timeoutSeconds * 1000, approval.status === "pending");
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string>();

  if (approval.status !== "pending") {
    return <div className={`approval ${approval.status}`}>{approval.note ?? (approval.status === "approved" ? "已批准" : "已拒绝")}</div>;
  }

  async function decide(approved: boolean, trust = false) {
    setSending(true);
    setError(undefined);
    try {
      await decideApproval(approval.requestId, approved, trust);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      setSending(false);
    }
  }

  return (
    <div className="approval pending">
      <div className="approval-title">需要你的批准</div>
      <div className="approval-reason">{approval.reason}</div>
      <pre className="approval-args">{commandOf(args)}</pre>
      <div className="approval-actions">
        <button type="button" className="primary" disabled={sending} onClick={() => void decide(true)}>
          批准执行
        </button>
        <button type="button" disabled={sending} onClick={() => void decide(false)}>
          拒绝
        </button>
        <button type="button" className="ghost" disabled={sending} onClick={() => void decide(true, true)} title="清空对话后撤销">
          本对话都信任
        </button>
        <span className="approval-timer">{remaining} 秒后自动拒绝</span>
      </div>
      {error && <div className="msg-error">{error}</div>}
    </div>
  );
}

function useCountdown(deadline: number, active: boolean): number {
  const [now, setNow] = useState(Date.now());
  useEffect(() => {
    if (!active) return;
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [active]);
  return Math.max(0, Math.ceil((deadline - now) / 1000));
}

/** run_command 显示命令本身，其他工具显示格式化后的参数 */
function commandOf(args: string): string {
  try {
    const obj = JSON.parse(args) as Record<string, unknown>;
    return typeof obj.command === "string" ? obj.command : JSON.stringify(obj, null, 2);
  } catch {
    return args;
  }
}

/** 参数摘要：取第一个字符串参数的值，比如 fs_read 显示路径，run_command 显示命令 */
function summarizeArgs(args: string): string {
  try {
    const obj = JSON.parse(args) as Record<string, unknown>;
    const first = Object.values(obj).find((v) => typeof v === "string") as string | undefined;
    if (!first) return "";
    return first.length > 60 ? first.slice(0, 60) + "…" : first;
  } catch {
    return "";
  }
}

function prettyJson(s: string): string {
  try {
    return JSON.stringify(JSON.parse(s), null, 2);
  } catch {
    return s;
  }
}
