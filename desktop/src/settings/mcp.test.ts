import { describe, expect, it } from "vitest";
import { MCP_PRESETS, missingCommandHint, splitCommand } from "./mcp";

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
