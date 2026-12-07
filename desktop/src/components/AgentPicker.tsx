import { useEffect, useState } from "react";
import { listAgents } from "../api/client";
import type { AgentView } from "../api/types";
import { useSessions } from "../state/sessions";
import { Icon } from "./Icon";
import { usePopover } from "./usePopover";

/** 只被其他 Agent 调用、不直接面向用户的 Agent，不在选择器里出现 */
const INTERNAL_AGENTS = new Set(["subagent", "camera-analyst"]);

/** 发消息用哪个 Agent：通用助手，或者 camera 这样的领域 Agent */
export function AgentPicker() {
  const { open, setOpen, ref } = usePopover();
  const agent = useSessions((s) => s.agent);
  const setAgent = useSessions((s) => s.setAgent);
  const [agents, setAgents] = useState<AgentView[]>([]);

  useEffect(() => {
    listAgents()
      .then((list) => setAgents(list.filter((a) => !INTERNAL_AGENTS.has(a.name))))
      .catch(() => setAgents([]));
  }, [open]);

  if (agents.length <= 1) return null;
  const current = agents.find((a) => a.name === agent);

  return (
    <div className="model-picker" ref={ref}>
      {open && (
        <div className="popover model-menu" role="menu">
          <div className="model-group-label">Agent</div>
          {agents.map((a) => (
            <button
              type="button"
              key={a.name}
              className={`model-item${a.name === agent ? " current" : ""}`}
              disabled={a.missingDependencies.length > 0}
              title={a.missingDependencies.length > 0 ? `缺少 ${a.missingDependencies.join("、")}` : a.description}
              onClick={() => {
                setAgent(a.name);
                setOpen(false);
              }}
            >
              <span>
                {a.name} <em className="effort-hint">{a.description}</em>
              </span>
              {a.name === agent && <Icon name="check" size={15} />}
            </button>
          ))}
        </div>
      )}
      <button type="button" className="chip" onClick={() => setOpen(!open)} title={current?.description ?? "选择 Agent"}>
        <span className="chip-text">{agent === "default" ? "通用助手" : agent}</span>
        <Icon name="chevronDown" size={14} />
      </button>
    </div>
  );
}
