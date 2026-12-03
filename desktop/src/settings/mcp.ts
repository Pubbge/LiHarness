/**
 * MCP 设置页用到的纯函数和常用服务器预设。
 */

export type McpField = {
  name: string;
  label: string;
  placeholder: string;
  /** 设置了 env 时，这个值作为同名环境变量传给服务器（保存在凭据文件里）；否则替换 args 里的 {name} */
  env?: string;
};

export type McpPreset = {
  id: string;
  name: string;
  desc: string;
  /** 运行前提，例如 Node.js（npx） */
  needs: string;
  command: string;
  args: string[];
  fields: McpField[];
};

/** 常用的 MCP 服务器。demoCommand 来自后端：随应用附带的演示服务器的启动命令 */
export function MCP_PRESETS(demoCommand: string | undefined): McpPreset[] {
  const presets: McpPreset[] = [];
  if (demoCommand) {
    const space = demoCommand.indexOf(" ");
    presets.push({
      id: "demo",
      name: "演示服务器",
      desc: "随应用附带的最小 MCP 服务器，不联网，适合先试通流程",
      needs: "python3",
      command: demoCommand.slice(0, space),
      args: [demoCommand.slice(space + 1)],
      fields: [],
    });
  }
  presets.push(
    {
      id: "filesystem",
      name: "文件系统",
      desc: "读写、搜索指定目录里的文件",
      needs: "Node.js（npx）",
      command: "npx",
      args: ["-y", "@modelcontextprotocol/server-filesystem", "{dir}"],
      fields: [{ name: "dir", label: "允许访问的目录", placeholder: "~/Documents" }],
    },
    {
      id: "memory",
      name: "知识图谱记忆",
      desc: "把实体和关系记在本地文件里，跨会话保留",
      needs: "Node.js（npx）",
      command: "npx",
      args: ["-y", "@modelcontextprotocol/server-memory"],
      fields: [],
    },
    {
      id: "thinking",
      name: "顺序思考",
      desc: "让模型把复杂问题拆成一步步推理，可以回头修正",
      needs: "Node.js（npx）",
      command: "npx",
      args: ["-y", "@modelcontextprotocol/server-sequential-thinking"],
      fields: [],
    },
    {
      id: "fetch",
      name: "网页抓取",
      desc: "抓取网页并转换成 Markdown 给模型阅读",
      needs: "uv（uvx）",
      command: "uvx",
      args: ["mcp-server-fetch"],
      fields: [],
    },
    {
      id: "git",
      name: "Git 仓库",
      desc: "查看指定仓库的状态、提交记录和 diff",
      needs: "uv（uvx）",
      command: "uvx",
      args: ["mcp-server-git", "--repository", "{repo}"],
      fields: [{ name: "repo", label: "仓库目录", placeholder: "~/project/LiHarness" }],
    },
    {
      id: "everything",
      name: "MCP 测试服务器",
      desc: "官方的协议测试服务器，演示工具、资源、提示词等全部能力",
      needs: "Node.js（npx）",
      command: "npx",
      args: ["-y", "@modelcontextprotocol/server-everything"],
      fields: [],
    },
  );
  return presets;
}

/** 按空白拆分命令行，单引号和双引号里的空白不拆 */
export function splitCommand(line: string): string[] {
  const parts: string[] = [];
  let current = "";
  let quote: string | null = null;
  let has = false;
  for (const ch of line.trim()) {
    if (quote) {
      if (ch === quote) quote = null;
      else current += ch;
    } else if (ch === '"' || ch === "'") {
      quote = ch;
      has = true;
    } else if (/\s/.test(ch)) {
      if (has || current) parts.push(current);
      current = "";
      has = false;
    } else {
      current += ch;
      has = true;
    }
  }
  if (has || current) parts.push(current);
  return parts;
}

/** 启动失败是因为找不到命令时，给出怎么解决的提示 */
export function missingCommandHint(error: string | undefined): string | null {
  if (!error || !/Cannot run program|No such file or directory|error=2/.test(error)) return null;
  return "找不到这个命令：请确认已经安装了它（npx 来自 Node.js，uvx 来自 uv），并从终端启动应用，让后端能在 PATH 里找到它。";
}
