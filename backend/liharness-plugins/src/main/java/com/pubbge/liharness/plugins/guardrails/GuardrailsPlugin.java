package com.pubbge.liharness.plugins.guardrails;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolApprovals;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 三层确定性护栏：输入与输出守卫（{@link InputOutputGuard}）、工具守卫（{@link ToolGuard}）、
 * 人工审批（{@link ApprovalDesk}，以 {@link ToolApprovals} 服务提供给需要审批的工具）。
 *
 * <p>同时为观测面板提供"护栏"与"工具箱"两块数据。清空对话时撤销对该会话的审批信任。
 */
public final class GuardrailsPlugin implements Plugin {

    public static final String ID = "guardrails";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "输入输出守卫、工具禁用、人工审批";
    }

    @Override
    public void apply(PluginContext context) {
        GuardrailsSettings settings = context.config().bind(GuardrailsSettings.class);
        SensitiveWords words = new SensitiveWords(settings.sensitiveWords());
        Set<String> disabled = Set.copyOf(settings.disabledTools());
        ApprovalDesk desk = new ApprovalDesk(settings.approvalTimeoutSeconds());

        context.register(ExtensionPoints.CONTENT_GUARD, new InputOutputGuard(settings.maxInputLength(), words));
        context.register(ExtensionPoints.TOOL_INTERCEPTOR, new ToolGuard(disabled, words));
        context.onDispose(desk::rejectAll);
        context.provide(ToolApprovals.class, desk);
        context.on(SessionEntry.class, entry -> {
            if (entry.event() instanceof SessionEvent.HistoryCleared) {
                desk.revokeTrust(entry.sessionId());
            }
        });

        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "guardrails";
            }

            @Override
            public Object inspect(String sessionId) {
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("maxInputLength", settings.maxInputLength());
                view.put("sensitiveWords", settings.sensitiveWords());
                view.put("disabledTools", settings.disabledTools());
                view.put("approvalTimeoutSeconds", settings.approvalTimeoutSeconds());
                view.put("trusted", sessionId != null && desk.isTrusted(sessionId));
                return view;
            }
        });
        Extensions<Tool> tools = context.extensions(ExtensionPoints.TOOL);
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "tools";
            }

            @Override
            public Object inspect(String sessionId) {
                return tools.all().stream()
                    .sorted(Comparator.comparing(Tool::name))
                    .map(t -> Map.of("name", t.name(), "description", t.description(), "enabled", !disabled.contains(t.name())))
                    .toList();
            }
        });
    }
}
