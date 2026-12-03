#!/usr/bin/env python3
"""演示用的 MCP 服务器：通过标准输入输出收发 JSON-RPC，提供 search_docs 和 translate 两个工具。

mcp 插件首次启动时把本文件复制到它的数据目录，面板上的 MCP 卡片会默认填好启动命令。
"""
import json
import sys

DOCS = {
    "agent loop": "Agent Loop：模型在循环里根据环境反馈调用工具，直到不再需要工具为止。",
    "mcp": "MCP：模型上下文协议，服务器实现一次，任何支持 MCP 的宿主都能接入。",
    "compaction": "上下文压缩：对话过长时把较早的内容写成摘要，保留最近的消息。",
}

DICTIONARY = {"你好": "hello", "谢谢": "thank you", "插件": "plugin", "会话": "session"}

TOOLS = [
    {
        "name": "search_docs",
        "description": "在演示文档库中按关键词搜索概念说明。",
        "inputSchema": {
            "type": "object",
            "properties": {"query": {"type": "string", "description": "关键词，例如 mcp"}},
            "required": ["query"],
        },
    },
    {
        "name": "translate",
        "description": "把常用中文词翻译成英文（演示词典）。",
        "inputSchema": {
            "type": "object",
            "properties": {"text": {"type": "string", "description": "要翻译的中文词"}},
            "required": ["text"],
        },
    },
]


def call_tool(name, arguments):
    if name == "search_docs":
        query = str(arguments.get("query", "")).lower()
        hits = [text for key, text in DOCS.items() if query and (query in key or key in query)]
        return "\n".join(hits) if hits else "没有找到与“%s”相关的文档" % query, False
    if name == "translate":
        text = str(arguments.get("text", "")).strip()
        return DICTIONARY.get(text, "词典里没有“%s”" % text), text not in DICTIONARY
    return "未知工具：%s" % name, True


def reply(message_id, result=None, error=None):
    message = {"jsonrpc": "2.0", "id": message_id}
    if error is not None:
        message["error"] = {"code": -32601, "message": error}
    else:
        message["result"] = result
    sys.stdout.write(json.dumps(message, ensure_ascii=False) + "\n")
    sys.stdout.flush()


for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    request = json.loads(line)
    method, message_id = request.get("method"), request.get("id")
    if message_id is None:
        continue  # 通知不需要回复
    if method == "initialize":
        reply(message_id, {
            "protocolVersion": "2024-11-05",
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "liharness-mock", "version": "0.1.0"},
        })
    elif method == "tools/list":
        reply(message_id, {"tools": TOOLS})
    elif method == "tools/call":
        params = request.get("params", {})
        text, is_error = call_tool(params.get("name"), params.get("arguments") or {})
        reply(message_id, {"content": [{"type": "text", "text": text}], "isError": is_error})
    else:
        reply(message_id, error="不支持的方法：%s" % method)
