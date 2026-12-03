package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.llm.ModelCatalog;
import java.util.Set;

/** 登记默认的对话 Agent {@code default}。 */
public final class AgentLoopPlugin implements Plugin {

    @Override
    public String id() {
        return "agent-loop";
    }

    @Override
    public String description() {
        return "调用模型回答用户的 Agent";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ModelCatalog.class);
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.AGENT, new AgentLoop(context.service(ModelCatalog.class)));
    }
}
