import type { ContextUsage, Entry, SessionEvent } from "../api/types";
import { durationMillis } from "./transcript";

/**
 * 把最近一个回合的记录转成执行时序图：四条生命线（用户、Harness、模型、工具）之间的一条条箭头。
 * 纯函数，界面只负责把步骤画出来。
 */

export const LANES = ["用户", "Harness", "模型", "工具"] as const;
export type Lane = 0 | 1 | 2 | 3;

export type Step = {
  from: Lane;
  to: Lane;
  label: string;
  /** call：调用；return：回传或观察；block：守卫拦截；self：Harness 内部动作 */
  kind: "call" | "return" | "block" | "self";
};

export type Trace = {
  steps: Step[];
  /** 调用模型的次数 */
  loops: number;
  tools: number;
  durationMs: number | null;
  /** 最近一次模型调用的上下文构成 */
  context: ContextUsage | null;
  running: boolean;
};

export const EMPTY_TRACE: Trace = { steps: [], loops: 0, tools: 0, durationMs: null, context: null, running: false };

/** 正在执行、还没有结果的工具（来自实时进度），画成没有回传的调用 */
export type LiveTool = { callId: string; name: string };

export function buildTrace(entries: Entry[], liveTools: LiveTool[] = []): Trace {
  let start = -1;
  for (let i = entries.length - 1; i >= 0; i--) {
    if (entries[i].event.type === "TurnStarted") {
      start = i;
      break;
    }
  }
  if (start < 0) return EMPTY_TRACE;

  const turn = entries.slice(start);
  const steps: Step[] = [];
  let loops = 0;
  let tools = 0;
  let context: ContextUsage | null = null;
  let inputBlocked = false;
  const called = new Set<string>();
  const blockedTools: string[] = [];
  const pendingCalls = new Map<string, string>();
  let finished: Extract<SessionEvent, { type: "TurnFinished" }> | null = null;

  for (const entry of turn) {
    const e = entry.event;
    switch (e.type) {
      case "UserMessage":
        steps.push({ from: 0, to: 1, label: `输入：${snippet(e.text || (e.attachments ?? []).map((a) => a.name).join("、"))}`, kind: "call" });
        break;
      case "GuardBlocked":
        if (e.stage === "INPUT") {
          inputBlocked = true;
          steps.push({ from: 1, to: 1, label: `输入守卫拦截：${snippet(e.reason, 28)}`, kind: "block" });
        } else if (e.stage === "TOOL") {
          blockedTools.push(e.subject);
          steps.push({ from: 1, to: 1, label: `工具守卫拦截 ${e.subject}`, kind: "block" });
        } else {
          steps.push({ from: 1, to: 1, label: "输出守卫替换回答", kind: "block" });
        }
        break;
      case "SkillActivated":
        steps.push({ from: 1, to: 1, label: `注入技能 ${e.name}`, kind: "self" });
        break;
      case "ModelCalled":
        if (loops === 0 && !inputBlocked) steps.splice(1, 0, { from: 1, to: 1, label: "输入守卫通过", kind: "self" });
        loops = e.step;
        context = e.context;
        steps.push({ from: 1, to: 2, label: `调用模型 #${e.step} · ≈${formatTokens(totalTokens(e.context))}`, kind: "call" });
        break;
      case "AssistantMessage":
        steps.push({
          from: 2,
          to: 1,
          label: e.toolCalls.length > 0 ? `要求调用 ${e.toolCalls.map((c) => c.name).join("、")}` : "返回最终回答",
          kind: "return",
        });
        e.toolCalls.forEach((c) => pendingCalls.set(c.id, c.name));
        break;
      case "ApprovalRequested":
        callTool(e.callId, e.toolName);
        steps.push({ from: 1, to: 0, label: `请求审批：${e.toolName}`, kind: "call" });
        break;
      case "ApprovalResolved":
        steps.push({ from: 0, to: 1, label: e.approved ? "批准" : `拒绝（${e.note}）`, kind: e.approved ? "return" : "block" });
        break;
      case "ToolCallFinished": {
        const blocked = blockedTools.indexOf(e.toolName);
        if (blocked >= 0 && !called.has(e.callId)) {
          blockedTools.splice(blocked, 1);
          pendingCalls.delete(e.callId);
          break;
        }
        callTool(e.callId, e.toolName);
        tools++;
        pendingCalls.delete(e.callId);
        steps.push({
          from: 3,
          to: 1,
          label: `${e.result.error ? "失败" : "结果"}：${snippet(e.result.output, 24)} · ${durationMillis(e.duration)}ms`,
          kind: e.result.error ? "block" : "return",
        });
        break;
      }
      case "Compacted":
        steps.push({ from: 1, to: 1, label: `上下文压缩：${e.messagesBefore} → ${e.kept + 1} 条`, kind: "self" });
        break;
      case "TurnFinished":
        finished = e;
        steps.push({ from: 1, to: 0, label: finishLabel(e), kind: e.outcome === "FAILED" ? "block" : "return" });
        break;
      default:
        break;
    }
  }
  if (!finished) {
    for (const t of liveTools) callTool(t.callId, t.name);
  }

  const startedAt = Date.parse(turn[0].at);
  const endEntry = finished ? turn.find((x) => x.event.type === "TurnFinished") : null;
  return {
    steps,
    loops,
    tools,
    durationMs: endEntry ? Date.parse(endEntry.at) - startedAt : null,
    context,
    running: finished === null,
  };

  function callTool(callId: string, name: string) {
    if (called.has(callId)) return;
    called.add(callId);
    steps.push({ from: 1, to: 3, label: `执行 ${name}`, kind: "call" });
  }
}

/** 最近一次模型调用的上下文构成（可能在更早的回合里） */
export function latestContext(entries: Entry[]): ContextUsage | null {
  for (let i = entries.length - 1; i >= 0; i--) {
    const e = entries[i].event;
    if (e.type === "ModelCalled") return e.context;
    if (e.type === "HistoryCleared") return null;
  }
  return null;
}

export function totalTokens(c: ContextUsage): number {
  return c.systemPrompt.tokens + c.tools.tokens + c.user.tokens + c.assistant.tokens + c.toolResults.tokens;
}

export function formatTokens(n: number): string {
  return n >= 1000 ? `${(n / 1000).toFixed(1)}K tokens` : `${n} tokens`;
}

function finishLabel(e: Extract<SessionEvent, { type: "TurnFinished" }>): string {
  switch (e.outcome) {
    case "COMPLETED":
      return "回答用户";
    case "BLOCKED":
      return "返回拦截说明";
    case "CANCELLED":
      return "已停止";
    case "MAX_STEPS":
      return "达到最大步数，中止";
    case "MAX_TOKENS":
      return "回答被截断";
    default:
      return `失败：${snippet(e.error ?? "", 24)}`;
  }
}

function snippet(text: string, max = 20): string {
  const line = text.replace(/\s+/g, " ").trim();
  return line.length > max ? `${line.slice(0, max)}…` : line;
}
