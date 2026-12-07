import { useEffect, useState } from "react";
import { deleteMcpServer, deleteSkill, listPlugins, reconnectMcp, saveMcpServer, setPluginEnabled, uploadSkills } from "../api/client";
import { FileDropZone } from "../components/FileDropZone";
import type { McpServerForm, Panels, PluginStatus } from "../api/types";
import { GuardrailsCard, ToolsCard } from "../observe/Cards";
import { useSessions } from "../state/sessions";
import { MCP_PRESETS, isHttpUrl, missingCommandHint, parsePairs, remoteHint, splitCommand, type McpPreset } from "./mcp";
import "../observe/observe.css";
import "./sections.css";

/** 进入设置页的某一栏时，重新读取一次观测数据 */
function usePanels(): [Panels, () => Promise<void>] {
  const panels = useSessions((s) => s.panels);
  const refresh = useSessions((s) => s.refreshPanels);
  useEffect(() => {
    void refresh();
  }, [refresh]);
  return [panels, refresh];
}

// ---------------- 工具与权限 ----------------

export function ToolsSettings() {
  const [panels, refresh] = usePanels();
  return (
    <div className="section-stack">
      <div className="card">
        <div className="card-title">
          <h4>护栏</h4>
          <p>不管模型说什么，这些规则都由程序执行</p>
        </div>
        <GuardrailsCard data={panels.guardrails} />
      </div>
      <div className="card">
        <div className="card-title">
          <h4>工具</h4>
          <p>关掉开关，模型就看不到也调用不了这个工具。MCP 服务器提供的工具以 mcp__ 开头</p>
        </div>
        <div className="tool-grid">
          <ToolsCard tools={panels.tools} onChange={refresh} />
        </div>
      </div>
    </div>
  );
}

// ---------------- 技能 ----------------

export function SkillsSettings() {
  const [panels, refresh] = usePanels();
  const skills = panels.skills ?? [];
  const [busy, setBusy] = useState<string>();
  const [message, setMessage] = useState<{ ok: boolean; text: string }>();

  async function upload(files: File[]) {
    const unsupported = files.find((f) => !/\.(md|zip)$/i.test(f.name));
    if (unsupported) return setMessage({ ok: false, text: `只能上传 .md 或 .zip 文件：${unsupported.name}` });
    setBusy("upload");
    setMessage(undefined);
    try {
      const installed = await uploadSkills(files);
      await refresh();
      setMessage({ ok: true, text: `已安装：${installed.join("、")}` });
    } catch (e) {
      setMessage({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setBusy(undefined);
    }
  }

  async function remove(name: string) {
    setBusy(name);
    setMessage(undefined);
    try {
      await deleteSkill(name);
      await refresh();
    } catch (e) {
      setMessage({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setBusy(undefined);
    }
  }

  return (
    <div className="section-stack">
      <div className="card">
        <div className="card-title">
          <h4>上传技能</h4>
          <p>同名技能会被替换，上传后立即生效</p>
        </div>
        <FileDropZone accept=".md,.zip" disabled={busy !== undefined} onFiles={(files) => void upload(files)}>
          <strong>{busy === "upload" ? "正在安装…" : "点击选择或把文件拖到这里"}</strong>
          <span>
            支持 <code>SKILL.md</code>、<code>名字.md</code>，或把技能文件夹（SKILL.md 加脚本、参考资料等附带文件）打包成 <code>.zip</code>；一个压缩包里可以有多个技能
          </span>
        </FileDropZone>
        {message && <p className={`banner ${message.ok ? "ok" : "bad"}`}>{message.text}</p>}
      </div>

      <div className="card">
        <div className="card-title">
          <h4>已安装的技能</h4>
          <p>技能清单常驻系统提示词；用户的话命中触发词时，才把整份 SKILL.md 注入本回合</p>
        </div>
        {skills.length === 0 && <p className="muted">还没有技能，上传一个试试</p>}
        {skills.map((s) => (
          <div key={s.name} className={`skill-row${s.active ? " active" : ""}`}>
            <div className="skill-head">
              <b>{s.name}</b>
              {s.active && <span className="chip-s ok">本回合已注入</span>}
              <div className="grow" />
              <button type="button" className="btn danger small" disabled={busy !== undefined} onClick={() => void remove(s.name)}>
                删除
              </button>
            </div>
            <p>{s.description}</p>
            <p className="obs-meta">触发词：{s.triggers.join("、") || "（无）"}</p>
            {s.resources && s.resources.length > 0 && (
              <p className="obs-meta" title={s.resources.join("\n")}>
                附带文件 {s.resources.length} 个：{s.resources.slice(0, 5).join("、")}
                {s.resources.length > 5 && " …"}
              </p>
            )}
          </div>
        ))}
      </div>
      <p className="settings-hint">
        技能保存在数据目录的 <code>plugins/skills/</code> 下，每个技能一个文件夹。手动修改文件后，在“插件”里停用再启用 skills 插件即可生效。
      </p>
    </div>
  );
}

// ---------------- MCP 服务器 ----------------

const TRANSPORT_TEXT: Record<string, string> = { stdio: "本机进程", http: "Streamable HTTP", sse: "SSE（旧版）" };

/** 编辑器的目标：一个常用预设、自定义本机命令、或远程服务器 */
type McpTarget = McpPreset | "stdio" | "remote";

export function McpSettings() {
  const [panels, refresh] = usePanels();
  const servers = panels.mcp?.servers ?? [];
  const [editing, setEditing] = useState<McpTarget | null>(null);
  const [busy, setBusy] = useState<string>();
  const [error, setError] = useState<string>();
  const presets = MCP_PRESETS(panels.mcp?.demoCommand);

  async function run(key: string, action: () => Promise<void>) {
    setBusy(key);
    setError(undefined);
    try {
      await action();
      await refresh();
      return true;
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
      return false;
    } finally {
      setBusy(undefined);
    }
  }

  async function connect(id: string, form: McpServerForm) {
    if (await run(id, () => saveMcpServer(id, form))) setEditing(null);
  }

  return (
    <div className="section-stack">
      {servers.length > 0 && (
        <div className="provider-list">
          {servers.map((s) => {
            const hint = s.transport === "stdio" || s.transport === "" ? missingCommandHint(s.error) : remoteHint(s.error, s.transport);
            return (
              <div key={s.id} className="provider-card">
                <div className="provider-avatar">{s.id.slice(0, 1).toUpperCase()}</div>
                <div className="provider-main">
                  <div className="provider-name">
                    <span className={`status-dot ${s.connected ? "ok" : "bad"}`} />
                    {s.id}
                    {s.transport && <span className="transport-tag">{TRANSPORT_TEXT[s.transport] ?? s.transport}</span>}
                    {s.serverName && <span className="muted"> · {s.serverName}</span>}
                  </div>
                  <code className="provider-url">{s.command}</code>
                  {s.connected ? (
                    <div className="chips">
                      {s.tools.length === 0 && <span className="muted">没有提供工具</span>}
                      {s.tools.map((t) => (
                        <span key={t} className="chip-s">
                          {t}
                        </span>
                      ))}
                    </div>
                  ) : (
                    <p className="banner bad">
                      连接失败：{s.error}
                      {hint && (
                        <>
                          <br />
                          {hint}
                        </>
                      )}
                    </p>
                  )}
                </div>
                <button type="button" className="btn danger" disabled={busy !== undefined} onClick={() => void run(s.id, () => deleteMcpServer(s.id))}>
                  删除
                </button>
              </div>
            );
          })}
          <div className="editor-actions">
            <div className="grow" />
            <button type="button" className="btn" disabled={busy !== undefined} onClick={() => void run("reconnect", reconnectMcp)}>
              {busy === "reconnect" ? "重新连接中…" : "全部重新连接"}
            </button>
          </div>
        </div>
      )}

      {!editing && error && <p className="banner bad">{error}</p>}

      {editing ? (
        <McpEditor
          target={editing}
          busy={busy !== undefined}
          error={error}
          taken={servers.map((s) => s.id)}
          onCancel={() => {
            setEditing(null);
            setError(undefined);
          }}
          onConnect={(id, form) => void connect(id, form)}
        />
      ) : (
        <div className="card">
          <div className="card-title">
            <h4>添加服务器</h4>
            <p>可以接本机命令启动的服务器（stdio），也可以接远程的 HTTP 服务器。它提供的工具会以 mcp__服务器__工具 的名字加入工具箱</p>
          </div>
          <div className="preset-grid">
            <button type="button" className="preset custom" onClick={() => setEditing("remote")}>
              <strong>远程服务器（HTTP）</strong>
              <span>填写服务器地址和请求头，支持 Streamable HTTP 和旧版 SSE</span>
            </button>
            <button type="button" className="preset custom" onClick={() => setEditing("stdio")}>
              <strong>本地命令（stdio）</strong>
              <span>填写启动命令和环境变量，接入任意本机 MCP 服务器</span>
            </button>
            {presets.map((p) => {
              const added = servers.some((s) => s.id === p.id);
              return (
                <button key={p.id} type="button" className="preset" disabled={added} onClick={() => setEditing(p)}>
                  <strong>
                    {p.name}
                    {added && <i>已添加</i>}
                  </strong>
                  <span>{p.desc}</span>
                  <em>需要 {p.needs}</em>
                </button>
              );
            })}
          </div>
        </div>
      )}

      <p className="settings-hint">
        本地命令由后端在本机启动：用到 <code>npx</code>、<code>uvx</code> 的服务器首次连接要下载，可能需要一分钟；如果提示找不到命令，请确认已安装 Node.js 或 uv。
        远程服务器的地址通常以 <code>/mcp</code>（Streamable HTTP）或 <code>/sse</code>（旧版）结尾。环境变量和请求头的值保存在凭据文件里，不会写进 settings.yaml。
      </p>
    </div>
  );
}

function McpEditor({
  target,
  busy,
  error,
  taken,
  onCancel,
  onConnect,
}: {
  target: McpTarget;
  busy: boolean;
  error: string | undefined;
  taken: string[];
  onCancel: () => void;
  onConnect: (id: string, form: McpServerForm) => void;
}) {
  const preset = typeof target === "object" ? target : null;
  const remote = target === "remote";
  const [id, setId] = useState(preset?.id ?? "");
  const [values, setValues] = useState<Record<string, string>>({});
  const [commandLine, setCommandLine] = useState("");
  const [envText, setEnvText] = useState("");
  const [transport, setTransport] = useState<"http" | "sse">("http");
  const [url, setUrl] = useState("");
  const [headerText, setHeaderText] = useState("");
  const [localError, setLocalError] = useState<string>();

  function submit() {
    setLocalError(undefined);
    if (!/^[A-Za-z0-9_-]+$/.test(id)) return setLocalError("名称只能包含字母、数字、短横线和下划线");
    if (taken.includes(id)) return setLocalError(`已经有一个叫 ${id} 的服务器了，换个名称`);
    let form: McpServerForm;
    if (preset) {
      const missing = preset.fields.find((f) => !values[f.name]?.trim());
      if (missing) return setLocalError(`请填写${missing.label}`);
      const fill = (s: string) => s.replace(/\{(\w+)\}/g, (_, k: string) => values[k]?.trim() ?? "");
      const env: Record<string, string> = {};
      preset.fields.filter((f) => f.env).forEach((f) => (env[f.env!] = values[f.name].trim()));
      form = { type: "stdio", command: preset.command, args: preset.args.map(fill), env };
    } else if (remote) {
      if (!isHttpUrl(url)) return setLocalError("请填写以 http:// 或 https:// 开头的服务器地址");
      const parsed = parsePairs(headerText, ":");
      if ("badLine" in parsed) return setLocalError(`请求头要写成 名称: 值：${parsed.badLine}`);
      form = { type: transport, url: url.trim(), headers: parsed.pairs };
    } else {
      const parts = splitCommand(commandLine);
      if (parts.length === 0) return setLocalError("请填写启动命令");
      const parsed = parsePairs(envText, "=");
      if ("badLine" in parsed) return setLocalError(`环境变量要写成 名称=值：${parsed.badLine}`);
      form = { type: "stdio", command: parts[0], args: parts.slice(1), env: parsed.pairs };
    }
    onConnect(id, form);
  }

  const title = preset ? `添加 ${preset.name}` : remote ? "添加远程服务器" : "添加本地命令服务器";
  const subtitle = preset
    ? preset.desc
    : remote
      ? "后端通过 HTTP 连接服务器。新服务器一般用 Streamable HTTP；只提供 /sse 地址的老服务器选 SSE（旧版）"
      : "stdio 传输：后端启动这个命令，通过标准输入输出和它通信";

  return (
    <div className="provider-editor">
      <div className="card-title">
        <h4>{title}</h4>
        <p>{subtitle}</p>
      </div>
      <div className="form-grid">
        <label>
          名称
          <input value={id} onChange={(e) => setId(e.target.value)} placeholder={remote ? "docs" : "github"} />
        </label>
        {remote && (
          <label>
            传输方式
            <select value={transport} onChange={(e) => setTransport(e.target.value as "http" | "sse")}>
              <option value="http">Streamable HTTP（推荐）</option>
              <option value="sse">SSE（旧版）</option>
            </select>
          </label>
        )}
        {preset?.fields.map((f) => (
          <label key={f.name}>
            {f.label}
            <input
              type={f.env ? "password" : "text"}
              value={values[f.name] ?? ""}
              placeholder={f.placeholder}
              onChange={(e) => setValues({ ...values, [f.name]: e.target.value })}
            />
          </label>
        ))}
        {remote && (
          <>
            <label className="wide">
              服务器地址
              <input
                value={url}
                onChange={(e) => setUrl(e.target.value)}
                placeholder={transport === "http" ? "https://example.com/mcp" : "http://127.0.0.1:8000/sse"}
              />
            </label>
            <label className="wide">
              请求头（可选，每行一个 名称: 值；值保存在凭据文件里）
              <textarea rows={3} value={headerText} onChange={(e) => setHeaderText(e.target.value)} placeholder="Authorization: Bearer <令牌>" />
            </label>
          </>
        )}
        {target === "stdio" && (
          <>
            <label className="wide">
              启动命令
              <input value={commandLine} onChange={(e) => setCommandLine(e.target.value)} placeholder="npx -y @modelcontextprotocol/server-filesystem ~/Documents" />
            </label>
            <label className="wide">
              环境变量（可选，每行一个 名称=值；值保存在凭据文件里）
              <textarea rows={3} value={envText} onChange={(e) => setEnvText(e.target.value)} placeholder="GITHUB_PERSONAL_ACCESS_TOKEN=ghp_xxx" />
            </label>
          </>
        )}
      </div>
      {preset && (
        <p className="settings-hint">
          将执行：<code>{[preset.command, ...preset.args.map((a) => a.replace(/\{(\w+)\}/g, (_, k: string) => values[k] || `<${k}>`))].join(" ")}</code>
        </p>
      )}
      {(localError || error) && <p className="banner bad">{localError ?? error}</p>}
      <div className="editor-actions">
        <div className="grow" />
        <button type="button" className="btn" onClick={onCancel} disabled={busy}>
          取消
        </button>
        <button type="button" className="btn primary" onClick={submit} disabled={busy}>
          {busy ? "连接中…" : "连接"}
        </button>
      </div>
    </div>
  );
}

// ---------------- 插件 ----------------

const STATE_TEXT: Record<PluginStatus["state"], string> = {
  ACTIVE: "运行中",
  WAITING: "等待依赖",
  FAILED: "启动失败",
  DISABLED: "已停用",
};

export function PluginSettings() {
  const [plugins, setPlugins] = useState<PluginStatus[]>();
  const [busy, setBusy] = useState<string>();
  const [error, setError] = useState<string>();
  const refreshPanels = useSessions((s) => s.refreshPanels);

  useEffect(() => {
    listPlugins().then(setPlugins).catch((e) => setError(String(e)));
  }, []);

  async function toggle(p: PluginStatus) {
    setBusy(p.id);
    setError(undefined);
    try {
      await setPluginEnabled(p.id, p.state === "DISABLED" || p.state === "FAILED");
      // 停用一个插件可能连带停用依赖它的插件，所以重新读取全部状态
      setPlugins(await listPlugins());
      await refreshPanels();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(undefined);
    }
  }

  if (!plugins) return error ? <p className="banner bad">{error}</p> : <p className="muted">正在读取插件…</p>;

  return (
    <div className="section-stack">
      {error && <p className="banner bad">{error}</p>}
      <div className="card plugin-list">
        {plugins.map((p) => (
          <div key={p.id} className="plugin-row">
            <div className="plugin-main">
              <div>
                <code>{p.id}</code>
                <span className={`plugin-state ${p.state.toLowerCase()}`}>{STATE_TEXT[p.state]}</span>
              </div>
              <p>{p.description}</p>
              {p.error && <p className="plugin-error">{p.error}</p>}
            </div>
            <label className="toggle" title={p.state === "DISABLED" ? "启用" : "停用"}>
              <input type="checkbox" checked={p.state !== "DISABLED"} disabled={busy !== undefined} onChange={() => void toggle(p)} />
              <span />
            </label>
          </div>
        ))}
      </div>
      <p className="settings-hint">停用的插件会记在 settings.yaml 里，重启后依然停用。停用一个插件时，依赖它的插件会自动跟着停用。</p>
    </div>
  );
}
