package com.pubbge.liharness.plugins.compaction;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.Sessions;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 每个顶层会话的回合结束后检查消息数，超过阈值就在后台压缩。压缩写入的事件会推送给界面，显示为压缩横幅。
 * 子会话生命周期短，不压缩。
 */
public final class CompactionPlugin implements Plugin {

    @Override
    public String id() {
        return "compaction";
    }

    @Override
    public String description() {
        return "对话过长时把较早的内容压缩成摘要";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Sessions.class, ModelCatalog.class);
    }

    @Override
    public void apply(PluginContext context) {
        CompactionSettings settings = context.config().bind(CompactionSettings.class);
        Sessions sessions = context.service(Sessions.class);
        Compactor compactor = new Compactor(context.service(ModelCatalog.class), settings);
        ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "liharness-compaction");
            thread.setDaemon(true);
            return thread;
        });
        context.onDispose(worker::shutdownNow);
        context.on(SessionEntry.class, entry -> {
            if (entry.event() instanceof SessionEvent.TurnFinished) {
                sessions.find(entry.sessionId())
                    .filter(session -> session.info().parentId() == null)
                    .ifPresent(session -> worker.execute(() -> compactor.compactIfNeeded(session)));
            }
        });
        context.register(ExtensionPoints.INSPECTOR, new Inspector() {
            @Override
            public String name() {
                return "compaction";
            }

            @Override
            public Object inspect(String sessionId) {
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("threshold", settings.threshold());
                view.put("keepRecent", settings.keepRecent());
                Session session = sessionId == null ? null : sessions.find(sessionId).orElse(null);
                view.put("messages", session == null ? 0 : session.messages().size());
                view.put("last", session == null ? null : lastCompaction(session));
                return view;
            }
        });
    }

    private static SessionEvent.Compacted lastCompaction(Session session) {
        SessionEvent.Compacted last = null;
        for (SessionEntry entry : session.entries()) {
            if (entry.event() instanceof SessionEvent.Compacted c) {
                last = c;
            } else if (entry.event() instanceof SessionEvent.HistoryCleared) {
                last = null;
            }
        }
        return last;
    }
}
