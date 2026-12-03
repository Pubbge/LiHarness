package com.pubbge.liharness.plugins.todo;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.session.Sessions;
import java.util.List;
import java.util.Set;

/**
 * 模型自己的计划：多步任务开始时用 todo 工具拆解步骤，每完成一步勾掉，界面实时显示。
 * 待办属于会话，由 todo 工具的调用历史重放得到。
 */
public final class TodoPlugin implements Plugin {

    @Override
    public String id() {
        return "todo";
    }

    @Override
    public String description() {
        return "让模型维护自己的任务清单";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Sessions.class);
    }

    @Override
    public void apply(PluginContext context) {
        Sessions sessions = context.service(Sessions.class);
        context.register(ExtensionPoints.TOOL, new TodoTool());
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "todo";
            }

            @Override
            public Object inspect(String sessionId) {
                return sessionId == null ? List.of() : sessions.find(sessionId).map(TodoList::of).map(TodoList::items).orElse(List.of());
            }
        });
    }
}
