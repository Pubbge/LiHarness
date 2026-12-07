package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.AgentProfile;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.prompt.SystemPromptAssembler;
import com.pubbge.liharness.tool.ToolFilter;
import com.pubbge.liharness.tool.ToolInvoker;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 为每份角色定义登记一个由 {@link AgentLoop} 驱动的 Agent。
 *
 * <p>内置两个角色：通用的 {@code default}，以及供 subagent 工具使用、不能再派生子代理的 {@code subagent}。
 * 角色目录中的同名 md 文件会覆盖内置角色。
 */
public final class AgentLoopPlugin implements Plugin {

    /** 子代理的角色名。 */
    public static final String SUBAGENT = "subagent";

    private static final String SUBAGENT_INSTRUCTIONS = """
        你是主代理派出的子代理，在独立的上下文里完成一个可以独立收敛的子任务。
        专注任务本身，需要事实时调用工具。完成后直接输出精炼的结论（不超过 200 字），
        不要寒暄、不要复述任务：你的输出会原样交还给主代理。""";

    @Override
    public String id() {
        return "agent-loop";
    }

    @Override
    public String description() {
        return "用“调用模型 → 执行工具”的循环驱动角色文件定义的 Agent";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(ModelCatalog.class, ToolInvoker.class, SystemPromptAssembler.class);
    }

    @Override
    public void apply(PluginContext context) {
        AgentLoopSettings settings = context.config().bind(AgentLoopSettings.class);
        int maxSteps = settings.maxSteps();
        Map<String, AgentProfile> profiles = new LinkedHashMap<>();
        for (AgentProfile builtin : builtins(maxSteps)) {
            profiles.put(builtin.name(), builtin);
        }
        for (Path directory : directories(context, settings)) {
            AgentProfileFile.loadDirectory(directory, maxSteps).forEach(p -> profiles.put(p.name(), p));
        }
        ModelCatalog models = context.service(ModelCatalog.class);
        ToolInvoker tools = context.service(ToolInvoker.class);
        SystemPromptAssembler prompts = context.service(SystemPromptAssembler.class);
        var guards = context.extensions(ExtensionPoints.CONTENT_GUARD);
        for (AgentProfile profile : profiles.values()) {
            context.register(ExtensionPoints.AGENT, new AgentLoop(profile, models, tools, prompts, guards));
        }
        context.provide(AgentLoopFactory.class, profile -> new AgentLoop(profile, models, tools, prompts, guards));
    }

    private static List<AgentProfile> builtins(int maxSteps) {
        return List.of(
            new AgentProfile("default", "通用助手：对话、调用工具完成任务", null, ToolFilter.ALL, "", maxSteps),
            new AgentProfile(SUBAGENT, "在独立上下文中完成一个子任务，只交回结论", null,
                ToolFilter.except(Set.of(SUBAGENT)), SUBAGENT_INSTRUCTIONS, Math.min(16, maxSteps)));
    }

    private static List<Path> directories(PluginContext context, AgentLoopSettings settings) {
        if (settings.profileDirectories() == null || settings.profileDirectories().isEmpty()) {
            return List.of(context.dataDirectory().resolve("agents"));
        }
        return settings.profileDirectories().stream()
            .map(dir -> Path.of(dir.startsWith("~/") ? System.getProperty("user.home") + dir.substring(1) : dir))
            .toList();
    }
}
