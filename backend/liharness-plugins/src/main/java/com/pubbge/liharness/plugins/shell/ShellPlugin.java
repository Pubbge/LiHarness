package com.pubbge.liharness.plugins.shell;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.tool.ToolApprovals;
import java.util.Set;

/**
 * 登记 run_command 工具。只读白名单内的命令直接执行，其余命令先请用户批准。
 * 依赖 {@link ToolApprovals}：没有审批能力时本插件不启动，不会有命令绕过审批执行。
 */
public final class ShellPlugin implements Plugin {

    @Override
    public String id() {
        return "shell";
    }

    @Override
    public String description() {
        return "在本机执行命令，白名单外的命令需要你批准";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ToolApprovals.class);
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new RunCommandTool(context.service(ToolApprovals.class)));
    }
}
