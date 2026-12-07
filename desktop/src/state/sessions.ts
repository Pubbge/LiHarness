import { create } from "zustand";
import {
  cancelTurn,
  clearSession,
  createSession,
  deleteAllSessions,
  deleteSession,
  getState,
  listSessions,
  renameSession,
  startTurn,
  subscribe,
} from "../api/client";
import type { Entry, LiveUpdate, Panels, SessionView } from "../api/types";
import type { LiveTool } from "./trace";
import { applyEntry, applyLive, EMPTY_TRANSCRIPT, type Transcript } from "./transcript";

/** 一个会话在前端的全部状态：原始记录（画时序图用）、由记录推导出的对话、正在执行的工具 */
export type SessionState = { entries: Entry[]; transcript: Transcript; liveTools: LiveTool[] };

const EMPTY_SESSION: SessionState = { entries: [], transcript: EMPTY_TRANSCRIPT, liveTools: [] };

type Store = {
  sessions: SessionView[];
  /** null 表示“新对话”草稿：还没发第一句话，后端还没有这个会话 */
  currentId: string | null;
  states: Record<string, SessionState>;
  panels: Panels;
  error: string | null;
  /** 发消息时使用的 Agent，默认 default */
  agent: string;

  refreshList: () => Promise<void>;
  refreshPanels: () => Promise<void>;
  select: (id: string | null) => void;
  /** attachments：已上传附件的 id */
  send: (text: string, attachments?: string[]) => Promise<void>;
  stop: () => Promise<void>;
  rename: (id: string, title: string) => Promise<void>;
  remove: (id: string) => Promise<void>;
  removeAll: () => Promise<void>;
  clearCurrent: () => Promise<void>;
  dismissError: () => void;
  setAgent: (agent: string) => void;
};

/** 会引起面板数据变化的事件：收到后重新读取观测面板 */
const PANEL_EVENTS = new Set(["TurnFinished", "Compacted", "HistoryCleared", "ToolCallFinished", "SkillActivated", "ApprovalResolved", "ModelCalled"]);
/** 会引起会话列表变化的事件：标题、运行状态、更新时间 */
const LIST_EVENTS = new Set(["TurnStarted", "TurnFinished", "Renamed"]);

export const useSessions = create<Store>((set, get) => {
  function update(id: string, change: (s: SessionState) => SessionState) {
    set((store) => ({ states: { ...store.states, [id]: change(store.states[id] ?? EMPTY_SESSION) } }));
  }

  function receive(id: string, entry: Entry) {
    update(id, (s) => {
      if (entry.sequence <= s.transcript.lastSequence) return s;
      const liveTools = entry.event.type === "ToolCallFinished" ? s.liveTools.filter((t) => t.callId !== (entry.event as { callId: string }).callId)
        : entry.event.type === "TurnFinished" ? [] : s.liveTools;
      return { entries: [...s.entries, entry], transcript: applyEntry(s.transcript, entry), liveTools };
    });
    if (PANEL_EVENTS.has(entry.event.type) && get().currentId === id) schedulePanels();
    if (LIST_EVENTS.has(entry.event.type)) void get().refreshList();
  }

  function receiveLive(id: string, update_: LiveUpdate) {
    update(id, (s) => ({
      ...s,
      transcript: applyLive(s.transcript, update_),
      liveTools: update_.type === "ToolCallStarted" ? [...s.liveTools, { callId: update_.callId, name: update_.toolName }] : s.liveTools,
    }));
  }

  let panelTimer: ReturnType<typeof setTimeout> | undefined;
  function schedulePanels() {
    clearTimeout(panelTimer);
    panelTimer = setTimeout(() => void get().refreshPanels(), 150);
  }

  /** 当前订阅的会话。同一时间只订阅正在查看的会话，切换时断开旧的，回来时从最后收到的序号继续 */
  let stream: { id: string; ctrl: AbortController } | null = null;
  function watch(id: string | null) {
    if (stream?.id === id) return;
    stream?.ctrl.abort();
    stream = null;
    if (!id) return;
    const ctrl = new AbortController();
    stream = { id, ctrl };
    void (async () => {
      while (!ctrl.signal.aborted) {
        try {
          const after = get().states[id]?.transcript.lastSequence ?? 0;
          await subscribe(id, after, { entry: (e) => receive(id, e), live: (u) => receiveLive(id, u) }, ctrl.signal);
        } catch (e) {
          if (ctrl.signal.aborted) return;
          if (e instanceof Error && /404|没有 id/.test(e.message)) return;
        }
        await new Promise((r) => setTimeout(r, 1000));
      }
    })();
  }

  async function guarded(action: () => Promise<void>) {
    try {
      await action();
    } catch (e) {
      set({ error: e instanceof Error ? e.message : String(e) });
    }
  }

  return {
    sessions: [],
    currentId: null,
    states: {},
    panels: {},
    error: null,
    agent: "default",

    setAgent: (agent) => set({ agent }),

    refreshList: () => guarded(async () => set({ sessions: await listSessions() })),

    refreshPanels: () =>
      guarded(async () => {
        const state = await getState(get().currentId);
        set({ panels: state.panels });
      }),

    select: (id) => {
      set({ currentId: id, error: null });
      watch(id);
      void get().refreshPanels();
    },

    send: (text, attachments) =>
      guarded(async () => {
        let id = get().currentId;
        if (!id) {
          const created = await createSession();
          id = created.id;
          set((s) => ({ sessions: [created, ...s.sessions], currentId: created.id }));
          watch(id);
        }
        set({ error: null });
        await startTurn(id, text, get().agent, attachments);
      }),

    stop: () =>
      guarded(async () => {
        const id = get().currentId;
        const turnId = id ? get().states[id]?.transcript.runningTurnId : null;
        if (turnId) await cancelTurn(turnId);
      }),

    rename: (id, title) =>
      guarded(async () => {
        const renamed = await renameSession(id, title);
        set((s) => ({ sessions: s.sessions.map((x) => (x.id === id ? renamed : x)) }));
      }),

    remove: (id) =>
      guarded(async () => {
        await deleteSession(id);
        set((s) => {
          const states = { ...s.states };
          delete states[id];
          return { sessions: s.sessions.filter((x) => x.id !== id), states };
        });
        if (get().currentId === id) get().select(null);
      }),

    removeAll: () =>
      guarded(async () => {
        await deleteAllSessions();
        await get().refreshList();
        const current = get().currentId;
        if (current && !get().sessions.some((s) => s.id === current)) get().select(null);
      }),

    clearCurrent: () =>
      guarded(async () => {
        const id = get().currentId;
        if (id) await clearSession(id);
      }),

    dismissError: () => set({ error: null }),
  };
});

/** 当前会话的状态（草稿时为空） */
export function useCurrentSession(): SessionState {
  return useSessions((s) => (s.currentId ? s.states[s.currentId] ?? EMPTY_SESSION : EMPTY_SESSION));
}

/** 侧边栏分组：今天 / 昨天 / 更早，按最近更新时间 */
export function groupByDay(sessions: SessionView[], now = Date.now()): { label: string; items: SessionView[] }[] {
  const start = new Date(now);
  start.setHours(0, 0, 0, 0);
  const today = start.getTime();
  const yesterday = today - 86_400_000;
  const groups = [
    { label: "今天", items: [] as SessionView[] },
    { label: "昨天", items: [] as SessionView[] },
    { label: "更早", items: [] as SessionView[] },
  ];
  for (const s of sessions) {
    const t = Date.parse(s.updatedAt);
    groups[t >= today ? 0 : t >= yesterday ? 1 : 2].items.push(s);
  }
  return groups.filter((g) => g.items.length > 0);
}
