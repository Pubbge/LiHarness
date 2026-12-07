import type { AttachmentInfo, Entry, LiveUpdate, SessionEvent, TokenUsage, TurnOutcome } from "../api/types";

/**
 * 把会话日志转成界面上的对话：一条条用户消息、助手回答、压缩横幅。
 *
 * 纯函数，所有输入只走两条路：applyEntry（落盘的记录）和 applyLive（实时进度）。
 * 逐字输出先以“草稿”形式显示；对应的 AssistantMessage 记录到达后，草稿被正式内容替换。
 */

export type ApprovalState = {
  requestId: string;
  reason: string;
  timeoutSeconds: number;
  /** 请求发出的时间（毫秒），用于倒计时 */
  requestedAt: number;
  status: "pending" | "approved" | "rejected";
  note?: string;
};

export type ToolPart = {
  kind: "tool";
  callId: string;
  name: string;
  args: string;
  status: "pending" | "running" | "waiting" | "ok" | "error" | "cancelled";
  progress?: string;
  result?: string;
  durationMs?: number;
  approval?: ApprovalState;
};

export type Part =
  | { kind: "text"; text: string; draft?: boolean }
  | { kind: "reasoning"; text: string; draft?: boolean }
  | { kind: "notice"; tone: "guard" | "warn"; text: string }
  | { kind: "skill"; name: string }
  | ToolPart;

export type AssistantItem = {
  kind: "assistant";
  turnId: string;
  agent: string;
  model?: string;
  parts: Part[];
  status: "streaming" | "done" | "error";
  outcome?: TurnOutcome;
  error?: string;
  usage?: TokenUsage;
  steps: number;
};

export type CompactedItem = {
  kind: "compacted";
  mode: "summary" | "sliding";
  messagesBefore: number;
  compacted: number;
  kept: number;
  summary: string;
};

export type ChatItem = { kind: "user"; text: string; attachments: AttachmentInfo[] } | AssistantItem | CompactedItem;

export type Transcript = {
  items: ChatItem[];
  /** 已经处理过的最大序号，重连时从这里继续 */
  lastSequence: number;
  /** 正在进行的回合 */
  runningTurnId: string | null;
  /** TurnStarted 已到、UserMessage 还没到时暂存的回合信息 */
  startingTurn: { turnId: string; agent: string } | null;
};

export const EMPTY_TRANSCRIPT: Transcript = { items: [], lastSequence: 0, runningTurnId: null, startingTurn: null };

/** 时长：后端写成 ISO-8601（如 PT0.25S），也兼容以秒为单位的数字 */
export function durationMillis(value: string | number): number {
  if (typeof value === "number") return Math.round(value * 1000);
  const m = /^PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?$/.exec(value);
  if (!m) return 0;
  return Math.round(((Number(m[1] ?? 0) * 60 + Number(m[2] ?? 0)) * 60 + Number(m[3] ?? 0)) * 1000);
}

const OUTCOME_TEXT: Partial<Record<TurnOutcome, string>> = { CANCELLED: "已停止" };

export function applyEntry(state: Transcript, entry: Entry): Transcript {
  if (entry.sequence <= state.lastSequence) return state;
  const next = reduce(state, entry.event, Date.parse(entry.at));
  return { ...next, lastSequence: entry.sequence };
}

function reduce(state: Transcript, e: SessionEvent, at: number): Transcript {
  switch (e.type) {
    case "TurnStarted":
      return { ...state, runningTurnId: e.turnId, startingTurn: { turnId: e.turnId, agent: e.agent } };
    case "UserMessage": {
      const items: ChatItem[] = [...state.items, { kind: "user", text: e.text, attachments: e.attachments ?? [] }];
      if (state.startingTurn) {
        items.push({ kind: "assistant", turnId: state.startingTurn.turnId, agent: state.startingTurn.agent, parts: [], status: "streaming", steps: 0 });
      }
      return { ...state, items, startingTurn: null };
    }
    case "HistoryCleared":
      return { ...state, items: [] };
    case "Compacted":
      return {
        ...state,
        items: [...state.items, { kind: "compacted", mode: e.mode, messagesBefore: e.messagesBefore, compacted: e.compacted, kept: e.kept, summary: e.summary }],
      };
    case "Renamed":
    case "DelegationStarted":
    case "DelegationFinished":
      return state;
    case "TurnFinished":
      return { ...updateAssistant(state, (a) => reduceAssistant(a, e, at)), runningTurnId: null };
    default:
      return updateAssistant(state, (a) => reduceAssistant(a, e, at));
  }
}

function reduceAssistant(a: AssistantItem, e: SessionEvent, at: number): AssistantItem {
  switch (e.type) {
    case "SkillActivated":
      return { ...a, parts: [...a.parts, { kind: "skill", name: e.name }] };
    case "ModelCalled":
      return { ...a, steps: e.step, model: e.model };
    case "AssistantMessage": {
      const parts = a.parts.filter((p) => !(("draft" in p) && p.draft));
      if (e.reasoning) parts.push({ kind: "reasoning", text: e.reasoning });
      if (e.text) parts.push({ kind: "text", text: e.text });
      for (const call of e.toolCalls) parts.push({ kind: "tool", callId: call.id, name: call.name, args: call.arguments, status: "pending" });
      return { ...a, parts, model: e.model ?? a.model };
    }
    case "GuardBlocked": {
      const label = { INPUT: "输入守卫", TOOL: "工具守卫", OUTPUT: "输出守卫" }[e.stage];
      return { ...a, parts: [...a.parts, { kind: "notice", tone: "guard", text: `${label}：${e.reason}` }] };
    }
    case "ApprovalRequested":
      return {
        ...a,
        parts: updateTool(a.parts, e.callId, {
          status: "waiting",
          approval: { requestId: e.requestId, reason: e.reason, timeoutSeconds: e.timeoutSeconds, requestedAt: at, status: "pending" },
        }),
      };
    case "ApprovalResolved":
      return {
        ...a,
        parts: a.parts.map((p) =>
          p.kind === "tool" && p.approval?.requestId === e.requestId
            ? { ...p, status: e.approved ? "running" : p.status, approval: { ...p.approval, status: e.approved ? "approved" : "rejected", note: e.note } }
            : p,
        ),
      };
    case "ToolCallFinished":
      return {
        ...a,
        parts: updateTool(a.parts, e.callId, { status: e.result.error ? "error" : "ok", result: e.result.output, durationMs: durationMillis(e.duration), progress: undefined }),
      };
    case "TurnFinished": {
      const parts = a.parts
        .map((p): Part => (p.kind === "tool" && !["ok", "error"].includes(p.status) ? { ...p, status: "cancelled" } : p))
        .map((p): Part => ("draft" in p && p.draft ? { ...p, draft: false } : p));
      const warn = e.outcome === "MAX_STEPS" || e.outcome === "MAX_TOKENS";
      if (warn && e.error) parts.push({ kind: "notice", tone: "warn", text: e.error });
      return {
        ...a,
        parts,
        status: e.outcome === "FAILED" || e.outcome === "CANCELLED" ? "error" : "done",
        outcome: e.outcome,
        error: e.outcome === "FAILED" || e.outcome === "CANCELLED" ? (e.error ?? OUTCOME_TEXT[e.outcome]) ?? undefined : undefined,
        usage: e.usage ?? undefined,
      };
    }
    default:
      return a;
  }
}

/** 实时进度只作用于正在进行的回合 */
export function applyLive(state: Transcript, update: LiveUpdate): Transcript {
  if (!state.runningTurnId) return state;
  return updateAssistant(state, (a) => {
    switch (update.type) {
      case "TextDelta":
        return { ...a, parts: appendDraft(a.parts, "text", update.text) };
      case "ReasoningDelta":
        return { ...a, parts: appendDraft(a.parts, "reasoning", update.text) };
      case "ToolCallStarted":
        return { ...a, parts: updateTool(a.parts, update.callId, { status: "running" }) };
      case "ToolProgress":
        return { ...a, parts: updateTool(a.parts, update.callId, { progress: update.message }) };
    }
  });
}

function updateAssistant(state: Transcript, change: (a: AssistantItem) => AssistantItem): Transcript {
  for (let i = state.items.length - 1; i >= 0; i--) {
    const item = state.items[i];
    if (item.kind === "assistant") {
      const items = [...state.items];
      items[i] = change(item);
      return { ...state, items };
    }
    if (item.kind === "user") break;
  }
  return state;
}

function appendDraft(parts: Part[], kind: "text" | "reasoning", text: string): Part[] {
  const last = parts[parts.length - 1];
  if (last && last.kind === kind && last.draft) return [...parts.slice(0, -1), { kind, text: last.text + text, draft: true }];
  return [...parts, { kind, text, draft: true }];
}

function updateTool(parts: Part[], callId: string, patch: Partial<ToolPart>): Part[] {
  return parts.map((p) => (p.kind === "tool" && p.callId === callId ? { ...p, ...patch } : p));
}

/** 一次性从全部记录构建，用于测试和初次加载 */
export function buildTranscript(entries: Entry[]): Transcript {
  return entries.reduce(applyEntry, EMPTY_TRANSCRIPT);
}
