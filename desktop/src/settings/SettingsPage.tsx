import { useState } from "react";
import type { ModelsOverview } from "../api/models";
import type { BackendStatus } from "../api/types";
import { Icon, Logo, type IconName } from "../components/Icon";
import { useTheme, type ThemeMode } from "../state/theme";
import { CameraCases } from "./CameraCases";
import { ModelSettings } from "./ModelSettings";
import { McpSettings, PluginSettings, SkillsSettings, ToolsSettings } from "./Sections";

/** 设置页的栏目 */
type Section = { id: string; label: string; desc: string; icon: IconName };

const SECTIONS: Section[] = [
  { id: "models", label: "模型", desc: "服务商、API Key 与默认模型", icon: "cpu" },
  { id: "mcp", label: "MCP 服务器", desc: "接入外部工具服务器", icon: "plug" },
  { id: "tools", label: "工具与权限", desc: "护栏规则与工具开关", icon: "shield" },
  { id: "skills", label: "技能", desc: "SKILL.md 技能说明书", icon: "book" },
  { id: "camera", label: "Camera 案例库", desc: "沉淀查清根因的 bug", icon: "folder" },
  { id: "plugins", label: "插件", desc: "查看与启停插件", icon: "puzzle" },
  { id: "appearance", label: "外观", desc: "浅色 / 深色主题", icon: "palette" },
  { id: "about", label: "关于", desc: "版本与后端信息", icon: "info" },
];

/**
 * 设置页：占满整个窗口，左边栏目、右边内容，左下角“返回应用”。
 */
export function SettingsPage({
  models,
  status,
  onModelsChange,
  onClose,
}: {
  models: ModelsOverview | undefined;
  status: BackendStatus;
  onModelsChange: (o: ModelsOverview) => void;
  onClose: () => void;
}) {
  const [active, setActive] = useState("models");
  const section = SECTIONS.find((s) => s.id === active) ?? SECTIONS[0];

  return (
    <div className="settings">
      <nav className="settings-nav">
        <div className="settings-brand">
          <Logo size={28} />
          <div>
            <strong>LiHarness</strong>
            <span>设置</span>
          </div>
        </div>
        {SECTIONS.map((s) => (
          <button key={s.id} type="button" className={`settings-nav-item${s.id === active ? " on" : ""}`} onClick={() => setActive(s.id)}>
            <Icon name={s.icon} size={16} />
            <span>
              <strong>{s.label}</strong>
              <small>{s.desc}</small>
            </span>
          </button>
        ))}
        <div className="grow" />
        <button type="button" className="btn back" onClick={onClose}>
          <Icon name="chevronLeft" size={15} /> 返回应用
        </button>
      </nav>

      <section className="settings-main">
        <header className="settings-header">
          <div>
            <h2>{section.label}</h2>
            <p>{section.desc}</p>
          </div>
          <button type="button" className="btn" onClick={onClose}>
            返回应用
          </button>
        </header>
        <div className="settings-content">
          {section.id === "models" ? (
            models ? <ModelSettings overview={models} onChange={onModelsChange} /> : <p className="muted">正在读取模型配置…</p>
          ) : section.id === "mcp" ? (
            <McpSettings />
          ) : section.id === "camera" ? (
            <CameraCases />
          ) : section.id === "tools" ? (
            <ToolsSettings />
          ) : section.id === "skills" ? (
            <SkillsSettings />
          ) : section.id === "plugins" ? (
            <PluginSettings />
          ) : section.id === "appearance" ? (
            <Appearance />
          ) : (
            <About status={status} />
          )}
        </div>
      </section>
    </div>
  );
}

function Appearance() {
  const { mode, setMode } = useTheme();
  const options: { id: ThemeMode; label: string; icon: IconName }[] = [
    { id: "light", label: "浅色", icon: "sun" },
    { id: "dark", label: "深色", icon: "moon" },
    { id: "system", label: "跟随系统", icon: "monitor" },
  ];
  return (
    <div className="card">
      <div className="card-title">
        <h4>主题</h4>
        <p>只影响这台电脑上的界面显示</p>
      </div>
      <div className="theme-options">
        {options.map((o) => (
          <button key={o.id} type="button" className={`theme-option${mode === o.id ? " on" : ""}`} onClick={() => setMode(o.id)}>
            <Icon name={o.icon} size={20} />
            {o.label}
          </button>
        ))}
      </div>
    </div>
  );
}

/** 关于：版本和后端进程信息。令牌不显示 */
function About({ status }: { status: BackendStatus }) {
  const rows: [string, string][] = [
    ["版本", "0.1.0"],
    ["后端状态", { starting: "启动中", ready: "已连接", failed: "启动失败", stopped: "已停止" }[status.state]],
  ];
  if (status.state === "ready") {
    rows.push(["后端地址", status.info.baseUrl], ["后端进程", `PID ${status.info.pid}`]);
  }
  if (status.state === "failed") rows.push(["错误", status.error]);
  return (
    <div className="card">
      <dl className="kv">
        {rows.map(([k, v]) => (
          <div key={k}>
            <dt>{k}</dt>
            <dd>{v}</dd>
          </div>
        ))}
      </dl>
    </div>
  );
}
