import { describe, expect, it } from "vitest";
import { MCP_PRESETS, isHttpUrl, missingCommandHint, parsePairs, splitCommand } from "./mcp";

describe("splitCommand", () => {
  it("splits on whitespace and keeps quoted spaces", () => {
    expect(splitCommand(`npx -y @modelcontextprotocol/server-filesystem "/Users/me/My Docs"`)).toEqual([
      "npx",
      "-y",
      "@modelcontextprotocol/server-filesystem",
      "/Users/me/My Docs",
    ]);
    expect(splitCommand("  uvx   mcp-server-fetch ")).toEqual(["uvx", "mcp-server-fetch"]);
    expect(splitCommand(`run ''`)).toEqual(["run", ""]);
    expect(splitCommand("")).toEqual([]);
  });
});

describe("MCP_PRESETS", () => {
  it("keeps the demo script path in one argument even with spaces", () => {
    const demo = MCP_PRESETS("python3 /Users/me/Library/Application Support/x/mock-mcp-server.py")[0];
    expect(demo.command).toBe("python3");
    expect(demo.args).toEqual(["/Users/me/Library/Application Support/x/mock-mcp-server.py"]);
  });

  it("omits the demo server when the backend does not offer it", () => {
    expect(MCP_PRESETS(undefined).some((p) => p.id === "demo")).toBe(false);
  });
});

describe("missingCommandHint", () => {
  it("explains a missing executable", () => {
    expect(missingCommandHint('Cannot run program "npx": error=2, No such file or directory')).not.toBeNull();
    expect(missingCommandHint("initialize 超时（60 秒）")).toBeNull();
  });
});

describe("parsePairs", () => {
  it("parses env lines and header lines", () => {
    expect(parsePairs("A=1\n\n B = x=y ", "=")).toEqual({ pairs: { A: "1", B: "x=y" } });
    expect(parsePairs("Authorization: Bearer abc\nX-Key:1", ":")).toEqual({ pairs: { Authorization: "Bearer abc", "X-Key": "1" } });
    expect(parsePairs("oops", "=")).toEqual({ badLine: "oops" });
  });
});

describe("isHttpUrl", () => {
  it("accepts http and https only", () => {
    expect(isHttpUrl("https://example.com/mcp")).toBe(true);
    expect(isHttpUrl(" http://127.0.0.1:8000/sse ")).toBe(true);
    expect(isHttpUrl("ws://x")).toBe(false);
    expect(isHttpUrl("example.com")).toBe(false);
  });
});
