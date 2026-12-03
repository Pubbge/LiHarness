import { useState } from "react";
import type { BackendStatus, SessionView } from "../api/types";
import { plannedHint } from "../features";
import { groupByDay, useSessions } from "../state/sessions";
import { Icon, Logo } from "./Icon";
import { usePopover } from "./usePopover";

/**
 * 左侧栏：标志、新对话、会话列表、设置入口。会话保存在后端，重启应用后还在。
 * 可以收起成一条只有图标的窄栏。
 */
export function Sidebar({
  status,
  collapsed,
  onToggle,
  onOpenSettings,
}: {
  status: BackendStatus;
  collapsed: boolean;
  onToggle: () => void;
  onOpenSettings: () => void;
}) {
  const { sessions, currentId, select, removeAll } = useSessions();
  const [query, setQuery] = useState("");
  const [searching, setSearching] = useState(false);
  const [confirming, setConfirming] = useState(false);

  if (collapsed) {
    return (
      <aside className="sidebar collapsed">
        <button type="button" className="icon-btn" onClick={onToggle} title="展开侧边栏">
          <Icon name="panel" size={18} />
        </button>
        <button type="button" className="icon-btn" onClick={() => select(null)} title="新对话">
          <Icon name="plus" size={18} />
        </button>
        <div className="grow" />
        <button type="button" className="icon-btn" onClick={onOpenSettings} title="设置">
          <Icon name="gear" size={18} />
        </button>
      </aside>
    );
  }

  const shown = query.trim() ? sessions.filter((s) => s.title.includes(query.trim())) : sessions;

  return (
    <aside className="sidebar">
      <div className="sidebar-head">
        <div className="brand">
          <Logo size={26} />
          <span className="brand-name">LiHarness</span>
          <span className="brand-tag">Java</span>
        </div>
        <button type="button" className="icon-btn" onClick={onToggle} title="收起侧边栏">
          <Icon name="panel" size={18} />
        </button>
      </div>

      <button type="button" className="new-chat" onClick={() => select(null)}>
        <Icon name="plus" size={16} /> 新对话
      </button>

      <div className="sidebar-tools">
        <button type="button" className={`icon-btn sm${searching ? " on" : ""}`} title="搜索会话" onClick={() => setSearching((v) => !v)}>
          <Icon name="search" size={15} />
        </button>
        <button type="button" className="icon-btn sm" title={plannedHint("workspace")} disabled>
          <Icon name="folder" size={15} />
        </button>
        {confirming ? (
          <span className="confirm">
            清空全部？
            <button type="button" className="link danger" onClick={() => void removeAll().then(() => setConfirming(false))}>
              确定
            </button>
            <button type="button" className="link" onClick={() => setConfirming(false)}>
              取消
            </button>
          </span>
        ) : (
          <button type="button" className="icon-btn sm" title="清空全部对话（正在回答的除外）" disabled={sessions.length === 0} onClick={() => setConfirming(true)}>
            <Icon name="trash" size={15} />
          </button>
        )}
      </div>
      {searching && <input className="sidebar-search" autoFocus placeholder="搜索会话标题" value={query} onChange={(e) => setQuery(e.target.value)} />}

      <nav className="session-list">
        {shown.length === 0 && <p className="session-empty">{query ? "没有匹配的会话" : "暂无对话"}</p>}
        {groupByDay(shown).map((g) => (
          <div key={g.label} className="session-group">
            <div className="session-group-label">{g.label}</div>
            {g.items.map((s) => (
              <SessionItem key={s.id} session={s} active={s.id === currentId} />
            ))}
          </div>
        ))}
      </nav>

      <div className="sidebar-foot">
        <button type="button" className="foot-btn" onClick={onOpenSettings}>
          <Icon name="gear" size={16} /> 设置
        </button>
        <BackendDot status={status} />
      </div>
    </aside>
  );
}

function SessionItem({ session, active }: { session: SessionView; active: boolean }) {
  const { select, rename, remove } = useSessions();
  const running = useSessions((s) => session.running || s.states[session.id]?.transcript.runningTurnId != null);
  const { open, setOpen, ref } = usePopover();
  const [editing, setEditing] = useState(false);

  if (editing) {
    return (
      <input
        className="session-rename"
        autoFocus
        defaultValue={session.title}
        onBlur={(e) => {
          const title = e.target.value.trim();
          if (title && title !== session.title) void rename(session.id, title);
          setEditing(false);
        }}
        onKeyDown={(e) => {
          if (e.key === "Enter") e.currentTarget.blur();
          if (e.key === "Escape") setEditing(false);
        }}
      />
    );
  }

  return (
    <div ref={ref} className={`session-item${active ? " active" : ""}`} onClick={() => select(session.id)}>
      {running && <span className="session-busy" title="正在回答" />}
      <span className="session-title">{session.title}</span>
      <button
        type="button"
        className="session-more"
        title="更多"
        onClick={(e) => {
          e.stopPropagation();
          setOpen(!open);
        }}
      >
        <Icon name="more" size={16} />
      </button>
      {open && (
        <div className="popover session-menu" onClick={(e) => e.stopPropagation()}>
          <button
            type="button"
            onClick={() => {
              setOpen(false);
              setEditing(true);
            }}
          >
            <Icon name="edit" size={14} /> 重命名
          </button>
          <button type="button" className="danger" disabled={running} onClick={() => void remove(session.id)}>
            <Icon name="trash" size={14} /> 删除
          </button>
        </div>
      )}
    </div>
  );
}

/** 后端连接状态的小圆点。界面上从不显示令牌 */
function BackendDot({ status }: { status: BackendStatus }) {
  const text = { starting: "后端启动中", ready: "后端已连接", failed: "后端启动失败", stopped: "后端已停止" }[status.state];
  const title = status.state === "ready" ? `${status.info.baseUrl} · PID ${status.info.pid}` : text;
  return (
    <span className={`backend-dot ${status.state}`} title={title}>
      <i /> {text}
    </span>
  );
}
