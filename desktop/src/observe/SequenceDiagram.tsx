import { forwardRef } from "react";
import { LANES, type Step, type Trace } from "../state/trace";

const ROW = 30;
const TOP = 34;
const PAD = 44;
const COLORS: Record<Step["kind"], string> = { call: "#2563eb", return: "#64748b", block: "#dc2626", self: "#0e8a6d" };

/**
 * 执行时序图：四条生命线，每一步是一条带文字的箭头。
 * 调用是实线，回传与观察是虚线，守卫拦截是红线，Harness 内部动作画成自环。
 */
export const SequenceDiagram = forwardRef<SVGSVGElement, { trace: Trace; width: number }>(function SequenceDiagram({ trace, width }, ref) {
  const laneX = (lane: number) => PAD + (lane * (width - PAD * 2)) / (LANES.length - 1);
  const height = TOP + trace.steps.length * ROW + 24;

  return (
    <svg ref={ref} xmlns="http://www.w3.org/2000/svg" width={width} height={height} viewBox={`0 0 ${width} ${height}`} className="seq-svg">
      <defs>
        {Object.entries(COLORS).map(([kind, color]) => (
          <marker key={kind} id={`arrow-${kind}`} viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">
            <path d="M0,0 L10,5 L0,10 z" fill={color} />
          </marker>
        ))}
      </defs>
      {LANES.map((name, i) => (
        <g key={name}>
          <text x={laneX(i)} y={14} textAnchor="middle" className="seq-lane">
            {name}
          </text>
          <line x1={laneX(i)} y1={22} x2={laneX(i)} y2={height - 8} className="seq-lifeline" />
        </g>
      ))}
      {trace.steps.map((step, i) => {
        const y = TOP + i * ROW + 12;
        const color = COLORS[step.kind];
        if (step.from === step.to) {
          const x = laneX(step.from);
          return (
            <g key={i} className="seq-step">
              <path d={`M${x},${y - 6} h18 v12 h-16`} fill="none" stroke={color} strokeWidth={1.4} markerEnd={`url(#arrow-${step.kind})`} />
              <text x={x + 24} y={y + 4} fill={color} className="seq-label">
                {step.label}
              </text>
            </g>
          );
        }
        const x1 = laneX(step.from);
        const x2 = laneX(step.to);
        return (
          <g key={i} className="seq-step">
            <line
              x1={x1}
              y1={y}
              x2={x2 + (x2 > x1 ? -2 : 2)}
              y2={y}
              stroke={color}
              strokeWidth={1.4}
              strokeDasharray={step.kind === "return" ? "5 4" : undefined}
              markerEnd={`url(#arrow-${step.kind})`}
            />
            <text x={(x1 + x2) / 2} y={y - 5} textAnchor="middle" fill={color} className="seq-label">
              {step.label}
            </text>
          </g>
        );
      })}
      {trace.running && <circle cx={laneX(1)} cy={TOP + trace.steps.length * ROW + 6} r={4} className="seq-pulse" />}
    </svg>
  );
});

/** 把画好的时序图导出为独立的 SVG 文件内容（样式内联，脱离页面也能显示） */
export function exportSvg(svg: SVGSVGElement): string {
  const clone = svg.cloneNode(true) as SVGSVGElement;
  const style = document.createElementNS("http://www.w3.org/2000/svg", "style");
  style.textContent =
    ".seq-lane{font:600 12px sans-serif;fill:#334155}.seq-lifeline{stroke:#cbd5e1;stroke-dasharray:3 4}.seq-label{font:11px sans-serif}.seq-pulse{fill:#0e8a6d}";
  clone.insertBefore(style, clone.firstChild);
  return '<?xml version="1.0" encoding="UTF-8"?>\n' + new XMLSerializer().serializeToString(clone);
}
