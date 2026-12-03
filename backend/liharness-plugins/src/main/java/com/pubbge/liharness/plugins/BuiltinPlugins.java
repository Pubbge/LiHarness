package com.pubbge.liharness.plugins;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.plugins.agentloop.AgentLoopPlugin;
import com.pubbge.liharness.plugins.memorystore.MemoryStorePlugin;
import com.pubbge.liharness.plugins.mock.MockPlugin;
import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
import java.util.List;

/** 随应用发布的插件。顺序只决定安装顺序，启动顺序由 {@link Plugin#requires()} 决定。 */
public final class BuiltinPlugins {

    private BuiltinPlugins() {
    }

    public static List<Plugin> all() {
        return List.of(
            new MemoryStorePlugin(),
            new MockPlugin(),
            new OpenAiPlugin(),
            new AgentLoopPlugin());
    }
}
