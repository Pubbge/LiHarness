/** 前后端共用的数据类型。 */

/** 后端连接信息，对应 Rust 的 BackendInfo */
export type BackendInfo = { baseUrl: string; token: string; pid: number };

/** 后端状态，对应 Rust 的 BackendStatus 枚举 */
export type BackendStatus =
  | { state: "starting" }
  | { state: "ready"; info: BackendInfo }
  | { state: "failed"; error: string }
  | { state: "stopped" };

export type TokenUsage = { input: number; output: number };

/** 发给后端的一条消息 */
export type ChatLine = { role: "user" | "assistant"; text: string };

export type FinishReason = "END_TURN" | "MAX_TOKENS";

/** 模型调用失败的分类，对应后端 ChatException.Kind */
export type FailureKind = "AUTHENTICATION" | "RATE_LIMITED" | "NETWORK" | "TIMEOUT" | "SERVER" | "BAD_REQUEST" | "PROTOCOL";

/** POST /api/chat 推送的事件 */
export type ChatEvent =
  | { type: "started"; turnId: string; model: string }
  | { type: "delta"; text: string }
  | { type: "reasoning"; text: string }
  | { type: "done"; model: string; finishReason: FinishReason; usage: TokenUsage }
  | { type: "cancelled" }
  | { type: "error"; message: string; kind: FailureKind; retryable: boolean };
