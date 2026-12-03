import { useState } from "react";
import { REASONING_EFFORTS, setReasoningEffort, type ModelsOverview } from "../api/models";
import { Icon } from "./Icon";
import { usePopover } from "./usePopover";

/**
 * 推理强度：越高思考越深、耗时越长。保存到 settings.yaml，下一次调用模型生效。
 * “默认”表示请求里不带这个字段，由模型服务决定。
 */
export function EffortPicker({ overview, onChange }: { overview: ModelsOverview | undefined; onChange: (o: ModelsOverview) => void }) {
  const { open, setOpen, ref } = usePopover();
  const [error, setError] = useState<string>();
  const current = REASONING_EFFORTS.find((e) => e.value === (overview?.reasoningEffort ?? null)) ?? REASONING_EFFORTS[0];

  async function choose(value: string | null) {
    setOpen(false);
    try {
      onChange(await setReasoningEffort(value));
      setError(undefined);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    }
  }

  return (
    <div className="model-picker" ref={ref}>
      {open && (
        <div className="popover model-menu" role="menu">
          <div className="model-group-label">推理强度（reasoning_effort）</div>
          {REASONING_EFFORTS.map((e) => (
            <button type="button" key={e.label} className={`model-item${e === current ? " current" : ""}`} onClick={() => void choose(e.value)}>
              <span>
                {e.label} <em className="effort-hint">{e.hint}</em>
              </span>
              {e === current && <Icon name="check" size={15} />}
            </button>
          ))}
          {error && <div className="model-group-label warn">{error}</div>}
        </div>
      )}
      <button type="button" className="chip" onClick={() => setOpen(!open)} title="推理强度">
        <span className="chip-text">推理 · {current.label}</span>
        <Icon name="chevronDown" size={14} />
      </button>
    </div>
  );
}
