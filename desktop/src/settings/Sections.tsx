import { useEffect, useState } from "react";
import { listPlugins, saveMcpServer, deleteMcpServer, setPluginEnabled } from "../api/client";
import type { McpServerForm, Panels, PluginStatus } from "../api/types";
import { GuardrailsCard, SkillsCard, ToolsCard } from "../observe/Cards";
import { useSessions } from "../state/sessions";
import { MCP_PRESETS, missingCommandHint, splitCommand, type McpPreset } from "./mcp";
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
  const [panels] = usePanels();
  return (
    <div className="section-stack">
      <div className="card">
        <div className="card-title">
          <h4>已安装的技能</h4>
          <p>技能清单常驻系统提示词；用户的话命中触发词时，才把整份 SKILL.md 注入本回合</p>
        </div>
        <SkillsCard skills={panels.skills} />
      </div>
      <p className="settings-hint">
        技能放在数据目录的 <code>plugins/skills/</code> 下，每个技能一个文件夹，里面是 <code>SKILL.md</code>。改完后在“插件”里停用再启用 skills 插件即可生效。
      </p>
    </div>
  );
}

// ---------------- MCP 服务器 ----------------

export function McpSettings() {
  const [panels, refresh] = usePanels();
  const servers = panels.mcp?.servers ?? [];
  const [editing, setEditing] = useState<McpPreset | "custom" | null>(null);
  const [busy, setBusy] = useState<string>();
  const [error, setError] = useState<string>();
  const presets = MCP_PRESETS(panels.mcp?.demoCommand);

  async function connect(id: string, form: McpServerForm) {
    setBusy(id);
    setError(undefined);
    try {
      await saveMcpServer(id, form);
      await refresh();
      setEditing(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(undefined);
    }
  }

  async function remove(id: string) {
    setBusy(id);
    try {
      await deleteMcpServer(id);
      await refresh();
    } finally {
      setBusy(undefined);
    }
  }

  return (
    <div className="section-stack">
      {servers.length > 0 && (
        <div className="provider-list">
          {servers.map((s) => (
            <div key={s.id} className="provider-card">
              <div className="provider-avatar">{s.id.slice(0, 1).toUpperCase()}</div>
              <div className="provider-main">
                <div className="provider-name">
                  <span className={`status-dot ${s.connected ? "ok" : "bad"}`} />
                  {s.id}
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
                    {missingCommandHint(s.error) && <><br />{missingCommandHint(s.error)}</>}
                  </p>
                )}
              </div>
              <button type="button" className="btn danger" disabled={busy === s.id} onClick={() => void remove(s.id)}>
                删除
              </button>
            </div>
          ))}
        </div>
      )}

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
            <p>点一个常用服务器，或者填写任意 stdio MCP 服务器的启动命令。它提供的工具会以 mcp__服务器__工具 的名字加入工具箱</p>
          </div>
          <div className="preset-grid">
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
            <button type="button" className="preset custom" onClick={() => setEditing("custom")}>
              <strong>自定义</strong>
              <span>填写启动命令和环境变量，接入任意 MCP 服务器</span>
            </button>
          </div>
        </div>
      )}

      <p className="settings-hint">
        服务器由后端在本机启动。用到 <code>npx</code>、<code>uvx</code> 的服务器首次连接要下载，可能需要一分钟；如果提示找不到命令，请确认已安装 Node.js 或 uv，并从终端用 <code>npm run tauri dev</code> 启动应用。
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
  target: McpPreset | "custom";
  busy: boolean;
  error: string | undefined;
  taken: string[];
  onCancel: () => void;
  onConnect: (id: string, form: McpServerForm) => void;
}) {
  const preset = target === "custom" ? null : target;
  const [id, setId] = useState(preset?.id ?? "");
  const [values, setValues] = useState<Record<string, string>>({});
  const [commandLine, setCommandLine] = useState("");
  const [envText, setEnvText] = useState("");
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
      form = { command: preset.command, args: preset.args.map(fill), env };
    } else {
      const parts = splitCommand(commandLine);
      if (parts.length === 0) return setLocalError("请填写启动命令");
      const env: Record<string, string> = {};
      for (const line of envText.split("\n").map((l) => l.trim()).filter(Boolean)) {
        const eq = line.indexOf("=");
        if (eq <= 0) return setLocalError(`环境变量要写成 名称=值：${line}`);
        env[line.slice(0, eq).trim()] = line.slice(eq + 1).trim();
      }
      form = { command: parts[0], args: parts.slice(1), env };
    }
    onConnect(id, form);
  }

  return (
    <div className="provider-editor">
      <div className="card-title">
        <h4>{preset ? `添加 ${preset.name}` : "添加自定义服务器"}</h4>
        <p>{preset ? preset.desc : "stdio 传输：后端启动这个命令，通过标准输入输出和它通信"}</p>
      </div>
      <div className="form-grid">
        <label>
          名称
          <input value={id} onChange={(e) => setId(e.target.value)} placeholder="github" />
        </label>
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
        {!preset && (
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
