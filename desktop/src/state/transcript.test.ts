import { describe, expect, it } from "vitest";
import type { Entry, SessionEvent } from "../api/types";
import { applyLive, buildTranscript, durationMillis, type AssistantItem } from "./transcript";

let seq = 0;
const at = (s: number) => new Date(1_700_000_000_000 + s * 1000).toISOString();
function entry(event: SessionEvent): Entry {
  seq += 1;
  return { sessionId: "s", sequence: seq, at: at(seq), agent: "default", event };
}
const usage = { input: 1, output: 1 };

function ctx() {
  const p = { count: 1, tokens: 10 };
  return { systemPrompt: p, tools: p, user: p, assistant: p, toolResults: p };
}

function toolTurn(): Entry[] {
  seq = 0;
  return [
    entry({ type: "TurnStarted", turnId: "t1", agent: "default" }),
    entry({ type: "UserMessage", text: "几点了" }),
    entry({ type: "ModelCalled", step: 1, model: "mock/echo", context: ctx() }),
    entry({ type: "AssistantMessage", text: "", reasoning: "", toolCalls: [{ id: "c1", name: "get_time", arguments: "{}" }], usage, model: "mock/echo" }),
    entry({ type: "ToolCallFinished", callId: "c1", toolName: "get_time", result: { output: "12:00", error: false }, duration: "PT0.25S" }),
    entry({ type: "ModelCalled", step: 2, model: "mock/echo", context: ctx() }),
    entry({ type: "AssistantMessage", text: "中午 12 点", reasoning: "", toolCalls: [], usage, model: "mock/echo" }),
    entry({ type: "TurnFinished", turnId: "t1", outcome: "COMPLETED", error: null, usage: { input: 2, output: 2 } }),
  ];
}

describe("buildTranscript", () => {
  it("turns a tool-using turn into a user message and one assistant answer", () => {
    const t = buildTranscript(toolTurn());
    expect(t.items.map((i) => i.kind)).toEqual(["user", "assistant"]);
    const a = t.items[1] as AssistantItem;
    expect(a.status).toBe("done");
    expect(a.steps).toBe(2);
    expect(a.parts.map((p) => p.kind)).toEqual(["tool", "text"]);
    expect(a.parts[0]).toMatchObject({ status: "ok", result: "12:00", durationMs: 250 });
    expect(t.runningTurnId).toBeNull();
  });

  it("appends streamed text to a draft while the turn runs", () => {
    let t = buildTranscript(toolTurn().slice(0, 6));
    expect(t.runningTurnId).toBe("t1");
    t = applyLive(t, { type: "TextDelta", text: "中午" });
    t = applyLive(t, { type: "TextDelta", text: " 12" });
    const parts = (t.items[1] as AssistantItem).parts;
    expect(parts[parts.length - 1]).toEqual({ kind: "text", text: "中午 12", draft: true });
  });

  it("replaces the draft with the recorded message", () => {
    const entries = toolTurn();
    let t = buildTranscript(entries.slice(0, 6));
    t = applyLive(t, { type: "TextDelta", text: "草稿" });
    t = buildTranscript(entries);
    const texts = (t.items[1] as AssistantItem).parts.filter((p) => p.kind === "text");
    expect(texts).toEqual([{ kind: "text", text: "中午 12 点" }]);
  });

  it("shows approval state on the tool card", () => {
    seq = 0;
    const t = buildTranscript([
      entry({ type: "TurnStarted", turnId: "t", agent: "default" }),
      entry({ type: "UserMessage", text: "执行命令 touch a" }),
      entry({ type: "AssistantMessage", text: "", reasoning: "", toolCalls: [{ id: "c", name: "run_command", arguments: "{}" }], usage, model: "m" }),
      entry({ type: "ApprovalRequested", requestId: "ap-1", callId: "c", toolName: "run_command", arguments: "{}", reason: "不在白名单", timeoutSeconds: 120 }),
    ]);
    expect((t.items[1] as AssistantItem).parts[0]).toMatchObject({ status: "waiting", approval: { requestId: "ap-1", status: "pending" } });
  });

  it("hides everything before a cleared history and shows compaction", () => {
    const entries = toolTurn();
    seq = entries.length;
    entries.push(entry({ type: "Compacted", summary: "s", keepFromSequence: 2, mode: "summary", messagesBefore: 18, compacted: 12, kept: 6 }));
    const items = buildTranscript(entries).items;
    expect(items[items.length - 1].kind).toBe("compacted");
    entries.push(entry({ type: "HistoryCleared" }));
    expect(buildTranscript(entries).items).toEqual([]);
  });

  it("marks blocked input as a guard notice", () => {
    seq = 0;
    const t = buildTranscript([
      entry({ type: "TurnStarted", turnId: "t", agent: "default" }),
      entry({ type: "UserMessage", text: "rm -rf /" }),
      entry({ type: "GuardBlocked", stage: "INPUT", subject: "用户输入", reason: "命中敏感规则" }),
      entry({ type: "TurnFinished", turnId: "t", outcome: "BLOCKED", error: "命中敏感规则", usage }),
    ]);
    const a = t.items[1] as AssistantItem;
    expect(a.parts).toEqual([{ kind: "notice", tone: "guard", text: "输入守卫：命中敏感规则" }]);
    expect(a.status).toBe("done");
  });
});

describe("durationMillis", () => {
  it("parses ISO-8601 durations and seconds", () => {
    expect(durationMillis("PT0.25S")).toBe(250);
    expect(durationMillis("PT1M2S")).toBe(62_000);
    expect(durationMillis(1.5)).toBe(1500);
  });
});
