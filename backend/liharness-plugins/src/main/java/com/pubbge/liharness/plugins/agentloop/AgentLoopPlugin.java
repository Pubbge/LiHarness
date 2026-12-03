package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.prompt.SystemPromptAssembler;
import com.pubbge.liharness.tool.ToolInvoker;
import java.util.Set;

/** 登记默认的 Agent {@code default}，由 {@link AgentLoop} 驱动。 */
public final class AgentLoopPlugin implements Plugin {

    @Override
    public String id() {
        return "agent-loop";
    }

    @Override
    public String description() {
        return "用“调用模型 → 执行工具”的循环驱动 Agent";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ModelCatalog.class, ToolInvoker.class, SystemPromptAssembler.class);
    }

    @Override
    public void apply(PluginContext context) {
        AgentLoopSettings settings = context.config().bind(AgentLoopSettings.class);
        context.register(ExtensionPoints.AGENT, new AgentLoop(settings.maxSteps(), context.service(ModelCatalog.class),
            context.service(ToolInvoker.class), context.service(SystemPromptAssembler.class),
            context.extensions(ExtensionPoints.CONTENT_GUARD)));
    }
}
