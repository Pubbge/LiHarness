/**
 * 前后端共用的数据类型。
 *
 * 会话是一份只追加的事件日志：后端每追加一条记录，就通过 SSE 推一条 `entry`；
 * 回合进行中的逐字输出等不落盘的进度通过 `live` 推送。界面上的对话、执行时序、上下文构成都由这些记录推导出来。
 * 字段与后端 liharness-api 中 session 包的 record 一一对应。
 */

/** 后端连接信息，对应 Rust 的 BackendInfo */
export type BackendInfo = { baseUrl: string; token: string; pid: number };

/** 后端状态，对应 Rust 的 BackendStatus 枚举 */
export type BackendStatus =
  | { state: "starting" }
  | { state: "ready"; info: BackendInfo }
  | { state: "failed"; error: string }
  | { state: "stopped" };

export type TokenUsage = { input: number; output: number };
export type ToolCall = { id: string; name: string; arguments: string };
export type ToolResult = { output: string; error: boolean };
export type ContextPart = { count: number; tokens: number };

/** 一次模型调用的上下文构成，token 为估算值 */
export type ContextUsage = {
  systemPrompt: ContextPart;
  tools: ContextPart;
  user: ContextPart;
  assistant: ContextPart;
  toolResults: ContextPart;
};

/** 聊天附件。path 是文件在本机的位置，只在会话记录里出现，上传接口不返回 */
export type AttachmentInfo = { id: string; name: string; mediaType: string; size: number; path?: string };

export type TurnOutcome = "COMPLETED" | "CANCELLED" | "FAILED" | "BLOCKED" | "MAX_STEPS" | "MAX_TOKENS";

/** 会话事件。type 是后端 record 的类名 */
export type SessionEvent =
  | { type: "TurnStarted"; turnId: string; agent: string }
  | { type: "UserMessage"; text: string; attachments?: AttachmentInfo[] }
  | { type: "SkillActivated"; name: string; characters: number }
  | { type: "ModelCalled"; step: number; model: string; context: ContextUsage }
  | { type: "AssistantMessage"; text: string; reasoning: string; toolCalls: ToolCall[]; usage: TokenUsage | null; model: string | null }
  | { type: "GuardBlocked"; stage: "INPUT" | "TOOL" | "OUTPUT"; subject: string; reason: string }
  | { type: "ApprovalRequested"; requestId: string; callId: string; toolName: string; arguments: string; reason: string; timeoutSeconds: number }
  | { type: "ApprovalResolved"; requestId: string; approved: boolean; note: string }
  | { type: "ToolCallFinished"; callId: string; toolName: string; result: ToolResult; duration: string | number }
  | { type: "DelegationStarted"; childSessionId: string; agent: string; input: string }
  | { type: "DelegationFinished"; childSessionId: string; outcome: TurnOutcome }
  | { type: "TurnFinished"; turnId: string; outcome: TurnOutcome; error: string | null; usage: TokenUsage | null }
  | { type: "Compacted"; summary: string; keepFromSequence: number; mode: "summary" | "sliding"; messagesBefore: number; compacted: number; kept: number }
  | { type: "HistoryCleared" }
  | { type: "Renamed"; title: string };

/** 会话日志中的一条记录 */
export type Entry = { sessionId: string; sequence: number; at: string; agent: string | null; event: SessionEvent };

/** 不落盘的实时进度 */
export type LiveUpdate =
  | { type: "TextDelta"; text: string }
  | { type: "ReasoningDelta"; text: string }
  | { type: "ToolCallStarted"; callId: string; toolName: string; arguments: string }
  | { type: "ToolProgress"; callId: string; message: string };

/** 侧边栏中的一个会话 */
export type SessionView = { id: string; title: string; createdAt: string; updatedAt: string; running: boolean };

/** 观测面板的数据，每块对应后端的一个 Inspector */
export type Panels = {
  memory?: Record<string, string>;
  todo?: { text: string; done: boolean }[];
  /** resources：技能目录里 SKILL.md 以外的附带文件 */
  skills?: { name: string; description: string; triggers: string[]; active: boolean; resources?: string[] }[];
  guardrails?: { maxInputLength: number; sensitiveWords: string[]; disabledTools: string[]; approvalTimeoutSeconds: number; trusted: boolean };
  tools?: { name: string; description: string; enabled: boolean }[];
  compaction?: { threshold: number; keepRecent: number; messages: number; last: Extract<SessionEvent, { type: "Compacted" }> | null };
  /** demoCommand：启动随应用附带的演示 MCP 服务器的完整命令 */
  mcp?: { servers: McpServerStatus[]; demoCommand: string };
};

export type StateView = { panels: Panels; runningTurnId: string | null };

export type AgentView = { name: string; description: string; missingDependencies: string[] };

/** 插件的状态，对应后端的 PluginStatus */
export type PluginStatus = { id: string; description: string; state: "WAITING" | "ACTIVE" | "FAILED" | "DISABLED"; error: string | null };

/** MCP 传输方式：本机进程、Streamable HTTP、旧版 HTTP + SSE */
export type McpTransport = "stdio" | "http" | "sse";

/** 一台 MCP 服务器的连接状态。command 是本机进程的启动命令，远程服务器则是 URL */
export type McpServerStatus = {
  id: string;
  transport: McpTransport | "";
  command: string;
  connected: boolean;
  serverName?: string;
  error?: string;
  tools: string[];
};

/**
 * 添加 MCP 服务器的表单。
 * - stdio：启动命令、参数（不经过 shell，路径里有空格也没关系）、环境变量；
 * - http / sse：服务器地址和请求头。
 * 环境变量和请求头的值保存在凭据文件里，不会写进 settings.yaml。
 */
export type McpServerForm =
  | { type: "stdio"; command: string; args: string[]; env: Record<string, string> }
  | { type: "http" | "sse"; url: string; headers: Record<string, string> };
