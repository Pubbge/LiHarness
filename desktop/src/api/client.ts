import { invoke } from "@tauri-apps/api/core";
// 注意：fetch 从 Tauri HTTP 插件导入，不是浏览器自带的那个。
// 请求由 Rust 进程发出，不涉及浏览器跨域，后端不需要开放 CORS；
// 能访问哪些地址由 capabilities/default.json 里的白名单决定（只允许 127.0.0.1）。
import { fetch } from "@tauri-apps/plugin-http";
import { readSse } from "./sse";
import type { AgentView, AttachmentInfo, BackendInfo, BackendStatus, Entry, LiveUpdate, McpServerForm, PluginStatus, SessionEvent, SessionView, StateView } from "./types";

/** 向 Rust 查询后端的地址和令牌 */
async function backend(): Promise<BackendInfo> {
  const status = await invoke<BackendStatus>("backend_status");
  if (status.state !== "ready") throw new Error("后端尚未就绪");
  return status.info;
}

/** 所有后端请求的唯一入口：自动拼地址、自动带令牌 */
export async function apiFetch(path: string, init: RequestInit = {}): Promise<Response> {
  const { baseUrl, token } = await backend();
  const headers = new Headers(init.headers);
  headers.set("Authorization", `Bearer ${token}`);
  return fetch(baseUrl + path, { ...init, headers });
}

/** 从错误响应里取出后端给的说明（响应体是 {"message": "..."}），取不到时用状态码兜底 */
export async function errorMessage(res: Response): Promise<string> {
  try {
    const body = (await res.json()) as { message?: string };
    if (body.message) return body.message;
  } catch {
    // 响应体不是 JSON
  }
  return `请求失败：HTTP ${res.status}`;
}

/** 发请求并解析 JSON；失败时抛出带后端说明的错误。204 返回 undefined */
export async function call<T>(path: string, init?: RequestInit): Promise<T> {
  const res = await apiFetch(path, init);
  if (!res.ok) throw new Error(await errorMessage(res));
  const text = res.status === 204 ? "" : await res.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

export const json = (method: string, data?: unknown): RequestInit => ({
  method,
  headers: { "Content-Type": "application/json" },
  body: data === undefined ? undefined : JSON.stringify(data),
});

// ---------------- 会话 ----------------

export const listSessions = () => call<SessionView[]>("/api/sessions");
export const createSession = () => call<SessionView>("/api/sessions", { method: "POST" });
export const deleteSession = (id: string) => call<void>(`/api/sessions/${id}`, { method: "DELETE" });
export const deleteAllSessions = () => call<void>("/api/sessions", { method: "DELETE" });
export const renameSession = (id: string, title: string) => call<SessionView>(`/api/sessions/${id}`, json("PATCH", { title }));
export const clearSession = (id: string) => call<void>(`/api/sessions/${id}/clear`, { method: "POST" });

export const startTurn = (sessionId: string, input: string, agent?: string, attachments?: string[]) =>
  call<{ turnId: string }>(`/api/sessions/${sessionId}/turns`, json("POST", { input, agent, attachments }));

/** 上传聊天附件，返回的 id 在发消息时引用 */
export async function uploadAttachments(files: File[]): Promise<AttachmentInfo[]> {
  const form = new FormData();
  files.forEach((f) => form.append("file", f, f.name));
  return call<AttachmentInfo[]>("/api/attachments", { method: "POST", body: form });
}
/** 删除还没发出去的附件 */
export const deleteAttachment = (id: string) => call<void>(`/api/attachments/${id}`, { method: "DELETE" });
export const cancelTurn = (turnId: string) => call<void>(`/api/turns/${turnId}`, { method: "DELETE" });

/** 后端推送的会话记录的原始形态：事件字段放在 event 里，类型名单独放在 type 里 */
type WireEntry = { sessionId: string; sequence: number; at: string; agent: string | null; type: string; event: Record<string, unknown> };
type WireLive = { sessionId: string; type: string; update: Record<string, unknown> };

export function toEntry(wire: WireEntry): Entry {
  return { sessionId: wire.sessionId, sequence: wire.sequence, at: wire.at, agent: wire.agent, event: { ...wire.event, type: wire.type } as SessionEvent };
}

export function toLive(wire: WireLive): LiveUpdate {
  return { ...wire.update, type: wire.type } as LiveUpdate;
}

/**
 * 订阅会话：先收到序号大于 after 的历史记录，之后是新记录和实时进度。
 * 连接断开时 resolve；调用方用 signal 主动取消。
 */
export async function subscribe(
  sessionId: string,
  after: number,
  handlers: { entry: (e: Entry) => void; live: (u: LiveUpdate) => void },
  signal: AbortSignal,
): Promise<void> {
  const res = await apiFetch(`/api/sessions/${sessionId}/events?after=${after}`, { headers: { Accept: "text/event-stream" }, signal });
  if (!res.ok) throw new Error(await errorMessage(res));
  await readSse(res, (m) => {
    if (m.event === "entry") handlers.entry(toEntry(JSON.parse(m.data) as WireEntry));
    else if (m.event === "live") handlers.live(toLive(JSON.parse(m.data) as WireLive));
  });
}

// ---------------- 观测面板与开关 ----------------

export const getState = (sessionId: string | null) => call<StateView>(`/api/state${sessionId ? `?sessionId=${sessionId}` : ""}`);
export const listAgents = () => call<AgentView[]>("/api/agents");
export const setToolEnabled = (name: string, enabled: boolean) => call<void>(`/api/tools/${encodeURIComponent(name)}`, json("PUT", { enabled }));
export const decideApproval = (requestId: string, approved: boolean, trustSession = false) =>
  call<void>(`/api/approvals/${requestId}`, json("POST", { approved, trustSession }));
/** 添加或替换一台 MCP 服务器。env 的值保存在凭据文件里，不会写进 settings.yaml */
export const saveMcpServer = (id: string, form: McpServerForm) => call<void>(`/api/mcp/servers/${encodeURIComponent(id)}`, json("PUT", form));
export const deleteMcpServer = (id: string) => call<void>(`/api/mcp/servers/${encodeURIComponent(id)}`, { method: "DELETE" });
/** 断开并重新连接全部 MCP 服务器 */
export const reconnectMcp = () => call<void>("/api/mcp/reconnect", { method: "POST" });

// ---------------- 技能 ----------------

/** 上传技能：SKILL.md、<名字>.md 或含 SKILL.md 的 zip，返回装好的技能名 */
export async function uploadSkills(files: File[]): Promise<string[]> {
  const form = new FormData();
  files.forEach((f) => form.append("file", f, f.name));
  const result = await call<{ installed: string[] }>("/api/skills", { method: "POST", body: form });
  return result.installed;
}
export const deleteSkill = (name: string) => call<void>(`/api/skills/${encodeURIComponent(name)}`, { method: "DELETE" });

// ---------------- 插件 ----------------

export const listPlugins = () => call<PluginStatus[]>("/api/plugins");
export const setPluginEnabled = (id: string, enabled: boolean) => call<PluginStatus>(`/api/plugins/${encodeURIComponent(id)}`, json("PUT", { enabled }));
