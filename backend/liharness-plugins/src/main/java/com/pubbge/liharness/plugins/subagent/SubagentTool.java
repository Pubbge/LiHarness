package com.pubbge.liharness.plugins.subagent;

import com.pubbge.liharness.agent.AgentResult;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;

/**
 * 把任务委派给名为 {@value #AGENT} 的 Agent。子代理的中间过程留在子会话里，主会话只拿到结论，
 * 避免大量中间观察挤占主上下文。子代理自身不能再使用本工具，由它的角色定义保证。
 */
final class SubagentTool implements Tool {

    static final String AGENT = "subagent";

    @Override
    public String name() {
        return "subagent";
    }

    @Override
    public String description() {
        return "把一个可以独立完成的子任务（调研、比较、深挖某个话题）派给子代理，在独立的上下文中执行，只交回精炼的结论。"
            + "需要多步检索或大量中间观察的任务使用它。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"task":{"type":"string","description":"子任务描述，必须自包含：子代理看不到主对话"}},"required":["task"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        String task = arguments.string("task").strip();
        if (task.isEmpty()) {
            return ToolResult.error("task 不能为空");
        }
        context.progress("子代理执行中…");
        AgentResult result = context.delegate(AGENT, task);
        if (!result.succeeded()) {
            return ToolResult.error("子代理没有完成：" + result.error());
        }
        return ToolResult.ok("【子代理结论】" + result.text());
    }
}
