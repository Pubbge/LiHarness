import { invoke } from "@tauri-apps/api/core";
// 注意：fetch 从 Tauri HTTP 插件导入，不是浏览器自带的那个。
// 请求由 Rust 进程发出，不涉及浏览器跨域，后端不需要开放 CORS；
// 能访问哪些地址由 capabilities/default.json 里的白名单决定（只允许 127.0.0.1）。
import { fetch } from "@tauri-apps/plugin-http";
import { readSse } from "./sse";
import type { BackendInfo, BackendStatus, ChatEvent, ChatLine } from "./types";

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

/**
 * 把整段对话发给后端，模型的回答以事件形式逐段交给 onEvent，流结束时 resolve。
 * 连接模型失败时后端直接返回错误响应，这里抛出带后端说明的错误。
 */
export async function chat(messages: ChatLine[], onEvent: (e: ChatEvent) => void): Promise<void> {
  const res = await apiFetch("/api/chat", {
    ...json("POST", { messages }),
    // 失败时后端返回 JSON，两种都要声明可以接受
    headers: { "Content-Type": "application/json", Accept: "text/event-stream, application/json" },
  });
  if (!res.ok) throw new Error(await errorMessage(res));
  await readSse(res, (m) => onEvent({ ...JSON.parse(m.data), type: m.event } as ChatEvent));
}

/** 请求停止一个回合 */
export const cancelTurn = (turnId: string) => call<void>(`/api/turns/${turnId}`, { method: "DELETE" });
