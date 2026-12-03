import { useEffect, useMemo, useState, type ReactNode } from "react";
import { useCurrentSession, useSessions } from "../state/sessions";
import { buildTrace, latestContext } from "../state/trace";
import { buildTrajectory, formatDuration, outcomeText, type Lane, type Row, type Trajectory } from "../state/trajectory";
import { CompactionCard, ContextCard, MemoryCard, SequenceCard, TodoCard } from "./Cards";
import "./observe.css";
import "./trace.css";

const LANES: { lane: Lane; label: string }[] = [
  { lane: "input", label: "INPUT" },
  { lane: "model", label: "MODEL" },
  { lane: "tools", label: "TOOLS" },
];

const KIND_LABEL: Record<Row["kind"], string> = {
  USER: "USER",
  MODEL: "MODEL",
  ASSISTANT: "ASSISTANT",
  TOOL: "TOOL",
  GUARD: "GUARD",
  APPROVAL: "APPROVAL",
  SKILL: "SKILL",
  DELEGATE: "AGENT",
  COMPACT: "COMPACT",
  TURN: "TURN",
};

/**
 * 轨迹视图：当前会话的执行过程。上面是统计数字和执行时间线，中间是最近一个回合的时序图，
 * 下面是按回合分组的步骤明细，最后是会话状态（上下文、记忆、待办、压缩）。
 */
export function TraceView() {
  const { entries, liveTools, transcript } = useCurrentSession();
  const panels = useSessions((s) => s.panels);
  const running = transcript.runningTurnId !== null;
  const now = useTicker(running);
  const trajectory = useMemo(() => buildTrajectory(entries, now), [entries, now]);
  const trace = useMemo(() => buildTrace(entries, liveTools), [entries, liveTools]);
  const [query, setQuery] = useState("");
  const [newestFirst, setNewestFirst] = useState(true);

  if (trajectory.turns.length === 0) {
    return <p className="tv-empty">暂无轨迹数据，发送消息后将自动记录完整的执行过程。</p>;
  }

  const q = query.trim().toLowerCase();
  const groups = trajectory.turns
    .map((g) => ({ ...g, rows: q ? g.rows.filter((r) => `${r.kind} ${r.text} ${r.detail}`.toLowerCase().includes(q)) : g.rows }))
    .filter((g) => g.rows.length > 0);
  const ordered = newestFirst ? [...groups].reverse().map((g) => ({ ...g, rows: [...g.rows].reverse() })) : groups;

  return (
    <div className="tv">
      <div className="tv-stats">
        <Stat value={formatDuration(trajectory.stats.durationMs)} label="DURATION" />
        <Stat value={String(trajectory.stats.turns)} label="TURNS" />
        <Stat value={String(trajectory.stats.tools)} label="TOOLS" />
        <Stat value={String(trajectory.stats.events)} label="EVENTS" />
        <div className="grow" />
        <input className="tv-search" placeholder="搜索轨迹…" value={query} onChange={(e) => setQuery(e.target.value)} />
      </div>

      <Card title="执行时间线" extra={<Legend />}>
        <Timeline trajectory={trajectory} />
      </Card>

      <Card title="最近一个回合 · 时序图">
        <SequenceCard trace={trace} />
      </Card>

      <Card
        title="执行步骤明细"
        extra={
          <button type="button" className="tv-sort" onClick={() => setNewestFirst((v) => !v)}>
            {newestFirst ? "最新在上 ↓" : "最早在上 ↑"}
          </button>
        }
      >
        {ordered.length === 0 && <p className="tv-empty small">没有匹配“{query}”的步骤</p>}
        {ordered.map((g) => (
          <div key={g.turn} className="tv-turn">
            <div className="tv-turn-head">
              <span className="tv-turn-tag">Turn {g.turn}</span>
              {g.outcome ? (
                <span className={`tv-outcome ${g.outcome === "COMPLETED" ? "ok" : g.outcome === "CANCELLED" ? "warn" : "bad"}`}>{outcomeText(g.outcome)}</span>
              ) : (
                <span className="tv-outcome running">进行中</span>
              )}
              {g.durationMs !== null && <span className="tv-turn-time">{formatDuration(g.durationMs)}</span>}
            </div>
            {g.rows.map((r) => (
              <StepRow key={r.sequence} row={r} />
            ))}
          </div>
        ))}
      </Card>

      <div className="tv-grid">
        <Card title="上下文构成">
          <ContextCard context={trace.context ?? latestContext(entries)} />
        </Card>
        <Card title="上下文压缩">
          <CompactionCard data={panels.compaction} />
        </Card>
        <Card title="跨轮记忆">
          <MemoryCard memory={panels.memory} />
        </Card>
        <Card title="待办清单">
          <TodoCard todos={panels.todo} />
        </Card>
      </div>
    </div>
  );
}

function Stat({ value, label }: { value: string; label: string }) {
  return (
    <span className="tv-stat">
      <b>{value}</b> {label}
    </span>
  );
}

function Card({ title, extra, children }: { title: string; extra?: ReactNode; children: ReactNode }) {
  return (
    <section className="tv-card">
      <header>
        <h4>{title}</h4>
        {extra}
      </header>
      {children}
    </section>
  );
}

function Legend() {
  return (
    <span className="tv-legend">
      <i className="input" /> Input <i className="model" /> Model <i className="tools" /> Tools
    </span>
  );
}

function Timeline({ trajectory }: { trajectory: Trajectory }) {
  const span = Math.max(1, trajectory.endMs - trajectory.startMs);
  const pos = (t: number) => ((t - trajectory.startMs) * 100) / span;
  const ticks = [0, 0.25, 0.5, 0.75, 1];
  return (
    <div className="tv-timeline">
      <div className="tv-axis">
        <span />
        <div>
          {ticks.map((t) => (
            <em key={t} style={{ left: `${t * 100}%` }}>
              {formatDuration(t * span)}
            </em>
          ))}
        </div>
      </div>
      {LANES.map(({ lane, label }) => (
        <div key={lane} className="tv-lane">
          <span>{label}</span>
          <div className="tv-track">
            {trajectory.segments
              .filter((s) => s.lane === lane)
              .map((s, i) => (
                <i
                  key={i}
                  className={lane}
                  style={{ left: `${pos(s.start)}%`, width: `${Math.max(0.6, pos(s.end) - pos(s.start))}%` }}
                  title={`${s.label} · ${formatDuration(s.end - s.start)}`}
                />
              ))}
          </div>
        </div>
      ))}
    </div>
  );
}

function StepRow({ row }: { row: Row }) {
  const time = new Date(row.at).toLocaleTimeString("zh-CN", { hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false });
  return (
    <div className={`tv-row ${row.kind.toLowerCase()} ${row.tone}`} title={row.detail || row.text}>
      <span className="tv-dot" />
      <span className="tv-seq">{row.sequence}</span>
      <span className="tv-kind">{KIND_LABEL[row.kind]}</span>
      <span className="tv-text">{row.text}</span>
      <span className="tv-time">{time}</span>
      <span className="tv-dur">{row.durationMs !== null ? formatDuration(row.durationMs) : "—"}</span>
      <span className="tv-tok">
        {row.tokensIn !== null && <span className="in">↑{row.tokensIn}</span>}
        {row.tokensOut !== null && <span className="out">↓{row.tokensOut}</span>}
        {row.tokensIn === null && row.tokensOut === null && "—"}
      </span>
    </div>
  );
}

/** 回合进行中时每秒刷新一次"现在"，让正在进行的段在时间线上往前长 */
function useTicker(active: boolean): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    setNow(Date.now());
    if (!active) return;
    const id = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [active]);
  return now;
}
