import { describe, expect, it } from "vitest";
import type { Entry, SessionEvent } from "../api/types";
import { buildTrace } from "./trace";

let seq = 0;
function entry(event: SessionEvent): Entry {
  seq += 1;
  return { sessionId: "s", sequence: seq, at: new Date(1_700_000_000_000 + seq * 100).toISOString(), agent: null, event };
}
const p = { count: 1, tokens: 500 };
const ctx = { systemPrompt: p, tools: p, user: p, assistant: p, toolResults: p };
const usage = { input: 1, output: 1 };

describe("buildTrace", () => {
  it("draws the loop: user → harness → model ⇄ tools → user", () => {
    seq = 0;
    const trace = buildTrace([
      entry({ type: "TurnStarted", turnId: "t", agent: "default" }),
      entry({ type: "UserMessage", text: "几点了" }),
      entry({ type: "ModelCalled", step: 1, model: "m", context: ctx }),
      entry({ type: "AssistantMessage", text: "", reasoning: "", toolCalls: [{ id: "c", name: "get_time", arguments: "{}" }], usage, model: "m" }),
      entry({ type: "ToolCallFinished", callId: "c", toolName: "get_time", result: { output: "12:00", error: false }, duration: "PT0.01S" }),
      entry({ type: "ModelCalled", step: 2, model: "m", context: ctx }),
      entry({ type: "AssistantMessage", text: "12 点", reasoning: "", toolCalls: [], usage, model: "m" }),
      entry({ type: "TurnFinished", turnId: "t", outcome: "COMPLETED", error: null, usage }),
    ]);
    expect(trace.steps.map((s) => `${s.from}${s.to}${s.kind[0]}`)).toEqual(["01c", "11s", "12c", "21r", "13c", "31r", "12c", "21r", "10r"]);
    expect(trace.loops).toBe(2);
    expect(trace.tools).toBe(1);
    expect(trace.running).toBe(false);
    expect(trace.durationMs).toBe(700);
    expect(trace.steps[2].label).toContain("2.5K tokens");
  });

  it("draws a blocked tool as a red self-arrow without calling the tool", () => {
    seq = 0;
    const trace = buildTrace([
      entry({ type: "TurnStarted", turnId: "t", agent: "default" }),
      entry({ type: "UserMessage", text: "几点了" }),
      entry({ type: "ModelCalled", step: 1, model: "m", context: ctx }),
      entry({ type: "AssistantMessage", text: "", reasoning: "", toolCalls: [{ id: "c", name: "get_time", arguments: "{}" }], usage, model: "m" }),
      entry({ type: "GuardBlocked", stage: "TOOL", subject: "get_time", reason: "已禁用" }),
      entry({ type: "ToolCallFinished", callId: "c", toolName: "get_time", result: { output: "已禁用", error: true }, duration: "PT0S" }),
    ]);
    expect(trace.steps.filter((s) => s.to === 3)).toEqual([]);
    expect(trace.steps.some((s) => s.kind === "block")).toBe(true);
    expect(trace.running).toBe(true);
  });

  it("only looks at the latest turn", () => {
    seq = 0;
    const trace = buildTrace([
      entry({ type: "TurnStarted", turnId: "a", agent: "default" }),
      entry({ type: "UserMessage", text: "一" }),
      entry({ type: "TurnFinished", turnId: "a", outcome: "COMPLETED", error: null, usage }),
      entry({ type: "TurnStarted", turnId: "b", agent: "default" }),
      entry({ type: "UserMessage", text: "二" }),
    ]);
    expect(trace.steps).toHaveLength(1);
    expect(trace.steps[0].label).toBe("输入：二");
  });
});
