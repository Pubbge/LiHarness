package com.pubbge.liharness.plugins.memory;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import com.pubbge.liharness.session.Sessions;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 跨轮记忆：模型用 memory 工具保存值得记住的事实，之后每一轮都会把它们放进系统提示词。
 *
 * <p>记忆属于会话，由会话里 memory 工具的调用历史重放得到，清空对话时一起清空。
 */
public final class MemoryPlugin implements Plugin {

    @Override
    public String id() {
        return "memory";
    }

    @Override
    public String description() {
        return "在一个会话中跨轮记住关键事实";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Sessions.class);
    }

    @Override
    public void apply(PluginContext context) {
        Sessions sessions = context.service(Sessions.class);
        context.register(ExtensionPoints.TOOL, new MemoryTool());
        context.register(ExtensionPoints.PROMPT_SECTION, new RememberedFacts());
        context.register(ExtensionPoints.INSPECTOR, new MemoryInspector(sessions));
    }

    /** 把已记住的事实放进系统提示词，模型不必每轮都调用工具读取。 */
    private static final class RememberedFacts implements PromptSection {

        @Override
        public String name() {
            return "memory";
        }

        @Override
        public int order() {
            return 150;
        }

        @Override
        public Optional<String> render(PromptContext context) {
            Map<String, String> facts = MemoryState.of(context.session());
            if (facts.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of("已记住的事实（来自 memory 工具）：\n" + facts.entrySet().stream()
                .map(e -> "- " + e.getKey() + "：" + e.getValue()).collect(Collectors.joining("\n")));
        }
    }

    /** 面板中的"跨轮记忆"：键值对。 */
    private record MemoryInspector(Sessions sessions) implements Inspector {

        @Override
        public String name() {
            return "memory";
        }

        @Override
        public Object inspect(String sessionId) {
            return sessionId == null ? Map.of() : sessions.find(sessionId).map(MemoryState::of).orElse(Map.of());
        }
    }
}
