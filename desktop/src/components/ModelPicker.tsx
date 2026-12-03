import { useState } from "react";
import { testModel, type ModelsOverview } from "../api/models";
import { Icon } from "./Icon";
import { usePopover } from "./usePopover";

/**
 * 输入框右下角的模型选择器：按服务商分组列出模型，当前用的打勾。
 * 选了以后写进 settings.yaml 的 defaultModel，下一次提问生效。可以在这里测试当前模型是否连得通。
 */
export function ModelPicker({
  overview,
  onSelect,
  onOpenSettings,
}: {
  overview: ModelsOverview | undefined;
  onSelect: (model: string) => void;
  onOpenSettings: () => void;
}) {
  const { open, setOpen, ref } = usePopover();
  const [test, setTest] = useState<{ ok: boolean; text: string } | "running">();

  const label = overview?.currentLabel ?? overview?.currentModel ?? "选择模型";
  const bad = Boolean(overview?.problem);

  async function runTest() {
    setTest("running");
    try {
      const result = await testModel();
      setTest({ ok: result.ok, text: result.message });
    } catch (e) {
      setTest({ ok: false, text: e instanceof Error ? e.message : String(e) });
    }
  }

  return (
    <div className="model-picker" ref={ref}>
      {open && overview && (
        <div className="popover model-menu" role="menu">
          {overview.problem && <div className="model-group-label warn">{overview.problem}</div>}
          {overview.providers.map((p) => (
            <div key={p.id} className="model-group">
              <div className="model-group-label">
                {p.name}
                {p.keySource === "MISSING" && <span className="warn">缺少 Key</span>}
              </div>
              {p.models.map((m) => {
                const value = `${p.id}/${m}`;
                const current = value === overview.currentModel;
                return (
                  <button
                    type="button"
                    key={value}
                    className={`model-item${current ? " current" : ""}`}
                    disabled={p.keySource === "MISSING"}
                    onClick={() => {
                      setOpen(false);
                      onSelect(value);
                    }}
                  >
                    <span>{m}</span>
                    {current && <Icon name="check" size={15} />}
                  </button>
                );
              })}
            </div>
          ))}
          <div className="menu-sep" />
          <button type="button" className="model-item muted" disabled={test === "running"} onClick={() => void runTest()}>
            <span>{test === "running" ? "测试中…" : "测试当前模型的连接"}</span>
          </button>
          {test && test !== "running" && <div className={`model-test ${test.ok ? "ok" : "bad"}`}>{test.text}</div>}
          <button
            type="button"
            className="model-item muted"
            onClick={() => {
              setOpen(false);
              onOpenSettings();
            }}
          >
            <span>
              <Icon name="gear" size={14} /> 管理模型服务商
            </span>
          </button>
        </div>
      )}
      <button type="button" className={`chip${bad ? " bad" : ""}`} onClick={() => setOpen(!open)} title={overview?.problem ?? label}>
        <i className="chip-dot" />
        <span className="chip-text">{label}</span>
        <Icon name="chevronDown" size={14} />
      </button>
    </div>
  );
}
