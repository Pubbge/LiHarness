package com.pubbge.liharness.plugins.subagent;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记 subagent 工具：把子任务派给名为 subagent 的 Agent，在独立的子会话里完成。 */
public final class SubagentPlugin implements Plugin {

    @Override
    public String id() {
        return "subagent";
    }

    @Override
    public String description() {
        return "把可独立完成的子任务派给子代理，主上下文只保留结论";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new SubagentTool());
    }
}
