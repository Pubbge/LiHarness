import type { Entry, SessionEvent, TurnOutcome } from "../api/types";
import { durationMillis } from "./transcript";

/**
 * 把会话记录整理成"轨迹"：统计数字、执行时间线（输入 / 模型 / 工具三条泳道）和按回合分组的步骤明细。
 * 纯函数，界面只负责画出来。从最后一次清空对话之后开始统计。
 */

export type Lane = "input" | "model" | "tools";

/** 时间线上的一段：毫秒时间戳 */
export type Segment = { lane: Lane; start: number; end: number; label: string };

export type RowKind = "USER" | "MODEL" | "ASSISTANT" | "TOOL" | "GUARD" | "APPROVAL" | "SKILL" | "DELEGATE" | "COMPACT" | "TURN";

export type Row = {
  sequence: number;
  kind: RowKind;
  /** 一行摘要 */
  text: string;
  /** 完整内容，鼠标悬停时显示 */
  detail: string;
  at: number;
  durationMs: number | null;
  tokensIn: number | null;
  tokensOut: number | null;
  tone: "normal" | "ok" | "bad" | "warn";
};

export type TurnGroup = {
  turn: number;
  rows: Row[];
  outcome: TurnOutcome | null;
  startedAt: number;
  durationMs: number | null;
};

export type Trajectory = {
  turns: TurnGroup[];
  segments: Segment[];
  /** 时间线的起点和终点 */
  startMs: number;
  endMs: number;
  stats: { durationMs: number; turns: number; tools: number; events: number };
};

export const EMPTY_TRAJECTORY: Trajectory = {
  turns: [],
  segments: [],
  startMs: 0,
  endMs: 0,
  stats: { durationMs: 0, turns: 0, tools: 0, events: 0 },
};

const OUTCOME_TEXT: Record<TurnOutcome, string> = {
  COMPLETED: "完成",
  CANCELLED: "已停止",
  FAILED: "失败",
  BLOCKED: "被拦截",
  MAX_STEPS: "达到最大步数",
  MAX_TOKENS: "回答被截断",
};

export function outcomeText(outcome: TurnOutcome): string {
  return OUTCOME_TEXT[outcome] ?? outcome;
}

export function buildTrajectory(entries: Entry[], now = Date.now()): Trajectory {
  let from = 0;
  for (let i = entries.length - 1; i >= 0; i--) {
    if (entries[i].event.type === "HistoryCleared") {
      from = i + 1;
      break;
    }
  }
  const list = entries.slice(from);
  if (list.length === 0) return EMPTY_TRAJECTORY;

  const turns: TurnGroup[] = [];
  const segments: Segment[] = [];
  let current: TurnGroup | null = null;
  let inputStart: number | null = null;
  let modelStart: number | null = null;
  let modelName = "";
  let tools = 0;

  const add = (row: Omit<Row, "tokensIn" | "tokensOut" | "durationMs" | "tone"> & Partial<Row>) => {
    if (!current) {
      // 没有 TurnStarted 的零散记录（例如压缩），归到一个单独的组里
      current = { turn: turns.length + 1, rows: [], outcome: null, startedAt: row.at, durationMs: null };
      turns.push(current);
    }
    current.rows.push({ durationMs: null, tokensIn: null, tokensOut: null, tone: "normal", ...row });
  };

  for (const entry of list) {
    const at = Date.parse(entry.at);
    const e = entry.event;
    const base = { sequence: entry.sequence, at };
    switch (e.type) {
      case "TurnStarted":
        current = { turn: turns.length + 1, rows: [], outcome: null, startedAt: at, durationMs: null };
        turns.push(current);
        inputStart = at;
        break;
      case "UserMessage": {
        const files = e.attachments ?? [];
        const names = files.map((f) => f.name).join("、");
        const text = files.length > 0 ? `${e.text}${e.text ? " " : ""}[附件：${names}]` : e.text;
        const detail = files.length > 0 ? `${e.text}\n\n附件：\n${files.map((f) => f.path ?? f.name).join("\n")}` : e.text;
        add({ ...base, kind: "USER", text: snippet(text), detail });
        break;
      }
      case "GuardBlocked":
        add({ ...base, kind: "GUARD", text: `${stageText(e.stage)}拦截：${snippet(e.reason, 60)}`, detail: `${e.subject}\n${e.reason}`, tone: "bad" });
        if (e.stage === "INPUT" && inputStart !== null) {
          segments.push({ lane: "input", start: inputStart, end: Math.max(at, inputStart + 1), label: "输入守卫拦截" });
          inputStart = null;
        }
        break;
      case "SkillActivated":
        add({ ...base, kind: "SKILL", text: `注入技能 ${e.name}（${e.characters} 字）`, detail: e.name });
        break;
      case "ModelCalled": {
        if (inputStart !== null) {
          segments.push({ lane: "input", start: inputStart, end: Math.max(at, inputStart + 1), label: "处理输入、组装上下文" });
          inputStart = null;
        }
        modelStart = at;
        modelName = e.model;
        const tokens = sumContext(e.context);
        add({ ...base, kind: "MODEL", text: `第 ${e.step} 次调用 ${e.model}，上下文约 ${tokens} tokens`, detail: e.model, tokensIn: tokens });
        break;
      }
      case "AssistantMessage": {
        const started = modelStart ?? at;
        segments.push({ lane: "model", start: started, end: Math.max(at, started + 1), label: e.model ?? modelName });
        modelStart = null;
        const calls = e.toolCalls.map((c) => c.name);
        const text = e.text.trim() ? snippet(e.text) : calls.length > 0 ? `请求调用 ${calls.join("、")}` : "（空回答）";
        add({
          ...base,
          kind: "ASSISTANT",
          text,
          detail: [e.text, ...e.toolCalls.map((c) => `${c.name} ${c.arguments}`)].filter(Boolean).join("\n"),
          durationMs: at - started,
          tokensIn: e.usage?.input ?? null,
          tokensOut: e.usage?.output ?? null,
          tone: "ok",
        });
        break;
      }
      case "ToolCallFinished": {
        tools += 1;
        const ms = durationMillis(e.duration);
        segments.push({ lane: "tools", start: at - ms, end: Math.max(at, at - ms + 1), label: e.toolName });
        add({
          ...base,
          kind: "TOOL",
          text: `${e.toolName} → ${snippet(e.result.output, 60)}`,
          detail: e.result.output,
          durationMs: ms,
          tone: e.result.error ? "bad" : "normal",
        });
        break;
      }
      case "ApprovalRequested":
        add({ ...base, kind: "APPROVAL", text: `请求批准 ${e.toolName}：${snippet(e.reason, 50)}`, detail: e.arguments, tone: "warn" });
        break;
      case "ApprovalResolved":
        add({ ...base, kind: "APPROVAL", text: e.approved ? "已批准" : `已拒绝${e.note ? `：${e.note}` : ""}`, detail: e.note, tone: e.approved ? "ok" : "bad" });
        break;
      case "DelegationStarted":
        add({ ...base, kind: "DELEGATE", text: `委派给 ${e.agent}：${snippet(e.input, 50)}`, detail: e.input });
        break;
      case "DelegationFinished":
        add({ ...base, kind: "DELEGATE", text: `子代理结束：${outcomeText(e.outcome)}`, detail: e.childSessionId, tone: e.outcome === "COMPLETED" ? "ok" : "bad" });
        break;
      case "Compacted":
        add({
          ...base,
          kind: "COMPACT",
          text: `压缩上下文：${e.messagesBefore} 条中较早的 ${e.compacted} 条${e.mode === "summary" ? "写成摘要" : "被丢弃"}，保留 ${e.kept} 条`,
          detail: e.summary,
        });
        break;
      case "TurnFinished": {
        const group = current as TurnGroup | null;
        if (group) {
          group.outcome = e.outcome;
          group.durationMs = at - group.startedAt;
        }
        if (inputStart !== null) {
          segments.push({ lane: "input", start: inputStart, end: Math.max(at, inputStart + 1), label: "处理输入" });
          inputStart = null;
        }
        if (modelStart !== null) {
          segments.push({ lane: "model", start: modelStart, end: Math.max(at, modelStart + 1), label: modelName });
          modelStart = null;
        }
        add({
          ...base,
          kind: "TURN",
          text: `回合结束：${outcomeText(e.outcome)}${e.error ? `（${snippet(e.error, 50)}）` : ""}`,
          detail: e.error ?? "",
          durationMs: group ? at - group.startedAt : null,
          tokensIn: e.usage?.input ?? null,
          tokensOut: e.usage?.output ?? null,
          tone: e.outcome === "COMPLETED" ? "ok" : e.outcome === "CANCELLED" ? "warn" : "bad",
        });
        current = null;
        break;
      }
      default:
        break;
    }
  }

  // 还在进行中的回合：未结束的段一直画到现在
  const last = turns[turns.length - 1];
  const running = last !== undefined && last.outcome === null && list.some((x) => x.event.type === "TurnStarted");
  if (running) {
    if (inputStart !== null) segments.push({ lane: "input", start: inputStart, end: now, label: "处理输入" });
    if (modelStart !== null) segments.push({ lane: "model", start: modelStart, end: now, label: modelName });
  }

  const startMs = Date.parse(list[0].at);
  const lastAt = Date.parse(list[list.length - 1].at);
  const endMs = Math.max(running ? now : lastAt, startMs + 1);
  const durationMs = turns.reduce((sum, t) => sum + (t.durationMs ?? (t === last && running ? now - t.startedAt : 0)), 0);

  return {
    turns,
    segments,
    startMs,
    endMs,
    stats: { durationMs, turns: turns.filter((t) => t.rows.some((r) => r.kind === "USER")).length, tools, events: list.length },
  };
}

/** 时长的显示：不到 1 秒显示毫秒，不到 1 分钟显示一位小数的秒，否则显示分和秒 */
export function formatDuration(ms: number): string {
  if (ms < 1000) return `${Math.max(0, Math.round(ms))}ms`;
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)}s`;
  const m = Math.floor(ms / 60_000);
  const s = Math.round((ms % 60_000) / 1000);
  return `${m}m${s}s`;
}

function stageText(stage: Extract<SessionEvent, { type: "GuardBlocked" }>["stage"]): string {
  return stage === "INPUT" ? "输入守卫" : stage === "TOOL" ? "工具守卫" : "输出守卫";
}

function sumContext(c: Extract<SessionEvent, { type: "ModelCalled" }>["context"]): number {
  return c.systemPrompt.tokens + c.tools.tokens + c.user.tokens + c.assistant.tokens + c.toolResults.tokens;
}

function snippet(text: string, max = 80): string {
  const line = text.replace(/\s+/g, " ").trim();
  return line.length > max ? `${line.slice(0, max)}…` : line;
}
