import { call, json } from "./client";
import type { ProtocolId } from "./modelForm";

/** Key 的来源。界面上只显示状态，任何接口都不会返回 Key 本身 */
export type KeySource = "SAVED" | "ENV" | "NOT_REQUIRED" | "MISSING";

/** 一个模型服务商 */
export type ProviderView = {
  id: string;
  name: string;
  baseUrl: string | null;
  /** 拼在 baseUrl 之后的路径，默认 /chat/completions */
  endpoint: string | null;
  models: string[];
  /** models 中能看图的模型：上传的图片只发给它们 */
  visionModels: string[];
  keySource: KeySource;
  requiresKey: boolean;
  /** 内置服务商（如 Mock）不能编辑 */
  editable: boolean;
};

/** 后端 GET /api/models 的返回 */
export type ModelsOverview = {
  currentModel: string | null;
  currentLabel: string | null;
  /** 配置的默认模型不能用的原因 */
  problem: string | null;
  providers: ProviderView[];
  /** 推理强度：minimal / low / medium / high；null 表示请求里不带这个字段 */
  reasoningEffort: string | null;
  settingsFile: string;
  credentialsFile: string;
};

/** 添加 / 编辑服务商的表单。apiKey 为空表示不修改已保存的 Key */
export type ProviderForm = {
  name: string;
  /** 接口格式。后端目前只支持 OpenAI 兼容格式，会忽略这个字段 */
  protocol?: ProtocolId;
  baseUrl: string;
  endpoint?: string;
  models: string[];
  apiKey?: string;
  requiresKey: boolean;
  /** 能看图的模型，必须在 models 里 */
  visionModels?: string[];
};

export const REASONING_EFFORTS = [
  { value: null, label: "默认", hint: "请求里不带推理强度" },
  { value: "minimal", label: "极简", hint: "minimal" },
  { value: "low", label: "低", hint: "low" },
  { value: "medium", label: "中", hint: "medium" },
  { value: "high", label: "高", hint: "high" },
] as const;

export const getModels = () => call<ModelsOverview>("/api/models");
export const selectModel = (model: string) => call<ModelsOverview>("/api/models/current", json("PUT", { model }));
export const setReasoningEffort = (effort: string | null) => call<ModelsOverview>("/api/models/reasoning-effort", json("PUT", { effort }));
export const saveProvider = (id: string, form: ProviderForm) =>
  call<ModelsOverview>(`/api/models/providers/${encodeURIComponent(id)}`, json("PUT", form));
export const deleteProvider = (id: string) => call<ModelsOverview>(`/api/models/providers/${encodeURIComponent(id)}`, { method: "DELETE" });
/** 发一条很短的请求确认连通；不传 model 时测试当前模型 */
export const testModel = (model?: string) =>
  call<{ ok: boolean; message: string; latencyMs: number }>("/api/models/test", json("POST", { model: model ?? null }));

export { chatCompletionsUrl, parseModelList, PROTOCOLS, requestUrl, type ProtocolId } from "./modelForm";
