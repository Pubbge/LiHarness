import { describe, expect, it } from "vitest";
import type { Entry, SessionEvent } from "../api/types";
import { buildTrajectory, formatDuration } from "./trajectory";

const T0 = 1_700_000_000_000;
let seq = 0;
function entry(offsetMs: number, event: SessionEvent): Entry {
  seq += 1;
  return { sessionId: "s", sequence: seq, at: new Date(T0 + offsetMs).toISOString(), agent: null, event };
}
const p = { count: 1, tokens: 100 };
const ctx = { systemPrompt: p, tools: p, user: p, assistant: p, toolResults: p };

describe("buildTrajectory", () => {
  it("groups a finished turn and draws input, model and tool lanes", () => {
    seq = 0;
    const t = buildTrajectory([
      entry(0, { type: "TurnStarted", turnId: "t", agent: "default" }),
      entry(10, { type: "UserMessage", text: "几点了" }),
      entry(50, { type: "ModelCalled", step: 1, model: "glm/glm-4.6", context: ctx }),
      entry(1050, { type: "AssistantMessage", text: "", reasoning: "", toolCalls: [{ id: "c", name: "get_time", arguments: "{}" }], usage: { input: 500, output: 20 }, model: "glm/glm-4.6" }),
      entry(1100, { type: "ToolCallFinished", callId: "c", toolName: "get_time", result: { output: "12:00", error: false }, duration: "PT0.04S" }),
      entry(1150, { type: "ModelCalled", step: 2, model: "glm/glm-4.6", context: ctx }),
      entry(2150, { type: "AssistantMessage", text: "现在 12 点", reasoning: "", toolCalls: [], usage: { input: 520, output: 8 }, model: "glm/glm-4.6" }),
      entry(2200, { type: "TurnFinished", turnId: "t", outcome: "COMPLETED", error: null, usage: { input: 1020, output: 28 } }),
    ]);

    expect(t.stats).toEqual({ durationMs: 2200, turns: 1, tools: 1, events: 8 });
    expect(t.turns).toHaveLength(1);
    expect(t.turns[0].outcome).toBe("COMPLETED");
    expect(t.turns[0].rows.map((r) => r.kind)).toEqual(["USER", "MODEL", "ASSISTANT", "TOOL", "MODEL", "ASSISTANT", "TURN"]);
    expect(t.turns[0].rows[2].text).toBe("请求调用 get_time");
    expect(t.turns[0].rows[2].durationMs).toBe(1000);
    expect(t.segments.map((s) => `${s.lane}:${s.end - s.start}`)).toEqual(["input:50", "model:1000", "tools:40", "model:1000"]);
  });

  it("starts after the last clear and extends a running model call to now", () => {
    seq = 0;
    const t = buildTrajectory(
      [
        entry(0, { type: "TurnStarted", turnId: "old", agent: "default" }),
        entry(5, { type: "HistoryCleared" }),
        entry(100, { type: "TurnStarted", turnId: "t", agent: "default" }),
        entry(110, { type: "UserMessage", text: "你好" }),
        entry(200, { type: "ModelCalled", step: 1, model: "mock/echo", context: ctx }),
      ],
      T0 + 1200,
    );
    expect(t.turns).toHaveLength(1);
    expect(t.turns[0].outcome).toBeNull();
    expect(t.stats.durationMs).toBe(1100);
    expect(t.segments.find((s) => s.lane === "model")).toMatchObject({ start: T0 + 200, end: T0 + 1200 });
    expect(t.endMs).toBe(T0 + 1200);
  });

  it("marks blocked input and failed tools", () => {
    seq = 0;
    const t = buildTrajectory([
      entry(0, { type: "TurnStarted", turnId: "t", agent: "default" }),
      entry(1, { type: "UserMessage", text: "rm -rf /" }),
      entry(2, { type: "GuardBlocked", stage: "INPUT", subject: "用户输入", reason: "包含敏感词 rm -rf" }),
      entry(3, { type: "TurnFinished", turnId: "t", outcome: "BLOCKED", error: null, usage: null }),
    ]);
    const rows = t.turns[0].rows;
    expect(rows[1]).toMatchObject({ kind: "GUARD", tone: "bad" });
    expect(rows[2]).toMatchObject({ kind: "TURN", tone: "bad", text: "回合结束：被拦截" });
  });

  it("returns an empty trajectory for an empty session", () => {
    expect(buildTrajectory([]).turns).toEqual([]);
  });
});

describe("formatDuration", () => {
  it("chooses a readable unit", () => {
    expect(formatDuration(250)).toBe("250ms");
    expect(formatDuration(5900)).toBe("5.9s");
    expect(formatDuration(125_000)).toBe("2m5s");
  });
});
