import { describe, expect, it } from "vitest";
import type { SessionView } from "../api/types";
import { groupByDay } from "./sessions";

const session = (id: string, updatedAt: string): SessionView => ({ id, title: id, createdAt: updatedAt, updatedAt, running: false });

describe("groupByDay", () => {
  it("groups by the day of the latest update", () => {
    const now = new Date(2026, 10, 30, 21, 0).getTime();
    const groups = groupByDay(
      [
        session("a", new Date(2026, 10, 30, 9, 0).toISOString()),
        session("b", new Date(2026, 10, 29, 23, 0).toISOString()),
        session("c", new Date(2026, 9, 1).toISOString()),
      ],
      now,
    );
    expect(groups.map((g) => [g.label, g.items.map((s) => s.id)])).toEqual([["今天", ["a"]], ["昨天", ["b"]], ["更早", ["c"]]]);
  });
});
