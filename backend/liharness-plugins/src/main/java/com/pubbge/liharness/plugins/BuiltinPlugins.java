package com.pubbge.liharness.plugins;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.plugins.agentloop.AgentLoopPlugin;
import com.pubbge.liharness.plugins.calculator.CalculatorPlugin;
import com.pubbge.liharness.plugins.camera.CameraPlugin;
import com.pubbge.liharness.plugins.compaction.CompactionPlugin;
import com.pubbge.liharness.plugins.filesystem.FilesystemPlugin;
import com.pubbge.liharness.plugins.guardrails.GuardrailsPlugin;
import com.pubbge.liharness.plugins.jsonlstore.JsonlStorePlugin;
import com.pubbge.liharness.plugins.mcp.McpPlugin;
import com.pubbge.liharness.plugins.memory.MemoryPlugin;
import com.pubbge.liharness.plugins.mock.MockPlugin;
import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
import com.pubbge.liharness.plugins.prompt.BasePromptPlugin;
import com.pubbge.liharness.plugins.shell.ShellPlugin;
import com.pubbge.liharness.plugins.skills.SkillsPlugin;
import com.pubbge.liharness.plugins.subagent.SubagentPlugin;
import com.pubbge.liharness.plugins.time.TimePlugin;
import com.pubbge.liharness.plugins.todo.TodoPlugin;
import com.pubbge.liharness.plugins.weather.WeatherPlugin;
import com.pubbge.liharness.plugins.web.WebPlugin;
import java.util.List;

/** 随应用发布的插件。顺序只决定安装顺序，启动顺序由 {@link Plugin#requires()} 决定。 */
public final class BuiltinPlugins {

    private BuiltinPlugins() {
    }

    public static List<Plugin> all() {
        return List.of(
            new JsonlStorePlugin(),
            new MockPlugin(),
            new OpenAiPlugin(),
            new GuardrailsPlugin(),
            new TimePlugin(),
            new CalculatorPlugin(),
            new WeatherPlugin(),
            new FilesystemPlugin(),
            new ShellPlugin(),
            new WebPlugin(),
            new MemoryPlugin(),
            new TodoPlugin(),
            new SubagentPlugin(),
            new SkillsPlugin(),
            new McpPlugin(),
            new CameraPlugin(),
            new CompactionPlugin(),
            new BasePromptPlugin(),
            new AgentLoopPlugin());
    }
}
