package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.runtime.kernel.EventBus;
import com.pubbge.liharness.session.LiveEntry;
import com.pubbge.liharness.session.LiveUpdate;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.SessionInfo;
import com.pubbge.liharness.session.SessionStore;
import com.pubbge.liharness.session.SessionSummary;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 以事件日志为唯一状态的会话。内存里缓存全部记录，追加时同步写入 {@link SessionStore}。
 *
 * <p>追加和发布在同一把锁内完成，订阅者收到记录的顺序与日志顺序一致。
 */
final class EventSourcedSession implements Session {

    static final String UNTITLED = "新对话";
    private static final int TITLE_LENGTH = 24;

    private final SessionInfo info;
    private final SessionStore store;
    private final EventBus events;
    private final Clock clock;
    private final List<SessionEntry> entries;

    EventSourcedSession(SessionInfo info, List<SessionEntry> loaded, SessionStore store, EventBus events,
            Clock clock) {
        this.info = info;
        this.store = store;
        this.events = events;
        this.clock = clock;
        this.entries = new ArrayList<>(loaded);
    }

    @Override
    public SessionInfo info() {
        return info;
    }

    @Override
    public synchronized List<SessionEntry> entries() {
        return List.copyOf(entries);
    }

    @Override
    public synchronized SessionEntry append(SessionEvent event, String agent) {
        SessionEntry entry = new SessionEntry(info.id(), entries.size() + 1L, Instant.now(clock), agent, event);
        store.append(entry);
        entries.add(entry);
        events.publish(entry);
        return entry;
    }

    @Override
    public void publish(LiveUpdate update) {
        events.publish(new LiveEntry(info.id(), update));
    }

    @Override
    public List<Message> messages() {
        return MessageProjection.project(entries());
    }

    synchronized SessionSummary summary() {
        String title = null;
        String firstInput = null;
        for (SessionEntry entry : entries) {
            if (entry.event() instanceof SessionEvent.Renamed renamed) {
                title = renamed.title();
            } else if (firstInput == null && entry.event() instanceof SessionEvent.UserMessage user) {
                firstInput = user.text().isBlank() && !user.attachments().isEmpty() ? user.attachments().get(0).name() : user.text();
            }
        }
        if (title == null) {
            title = firstInput == null ? UNTITLED : abbreviate(firstInput);
        }
        Instant updated = entries.isEmpty() ? info.createdAt() : entries.get(entries.size() - 1).at();
        return new SessionSummary(info.id(), title, info.createdAt(), updated);
    }

    private static String abbreviate(String text) {
        String line = text.strip().lines().findFirst().orElse("");
        return line.isEmpty() ? UNTITLED : line.length() > TITLE_LENGTH ? line.substring(0, TITLE_LENGTH) + "…" : line;
    }
}
