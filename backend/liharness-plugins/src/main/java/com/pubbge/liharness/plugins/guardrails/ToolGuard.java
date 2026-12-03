package com.pubbge.liharness.plugins.guardrails;

import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.tool.ToolInterceptor;
import com.pubbge.liharness.tool.ToolInvocation;
import com.pubbge.liharness.tool.ToolResult;
import java.util.Optional;
import java.util.Set;

/**
 * 工具调用的第一道关：被禁用的工具直接拒绝，命令里含敏感词的 run_command 直接拦截。
 * 是否允许由宿主的规则决定，与模型怎么说无关。拦截会记入会话，时序图上显示为红色。
 */
final class ToolGuard implements ToolInterceptor {

    private final Set<String> disabledTools;
    private final SensitiveWords words;

    ToolGuard(Set<String> disabledTools, SensitiveWords words) {
        this.disabledTools = disabledTools;
        this.words = words;
    }

    @Override
    public String name() {
        return "tool-guard";
    }

    @Override
    public int order() {
        return 0;
    }

    @Override
    public ToolResult intercept(ToolInvocation invocation, Chain chain) throws Exception {
        String tool = invocation.tool().name();
        Optional<String> reason = Optional.empty();
        if (disabledTools.contains(tool)) {
            reason = Optional.of("工具 " + tool + " 已被禁用（权限规则）");
        } else if (tool.equals("run_command")) {
            reason = words.find(invocation.arguments().optionalString("command").orElse(""))
                .map(w -> "命令命中敏感规则「" + w + "」，已被工具守卫拦截");
        }
        if (reason.isEmpty()) {
            return chain.proceed(invocation);
        }
        invocation.context().session().append(
            new SessionEvent.GuardBlocked(SessionEvent.GuardBlocked.Stage.TOOL, tool, reason.get()), null);
        return ToolResult.error(reason.get() + "。不要重复尝试，换一种方式完成任务或直接告诉用户。");
    }
}
