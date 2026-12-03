package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.runtime.kernel.EventBus;
import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionInfo;
import com.pubbge.liharness.session.SessionStore;
import com.pubbge.liharness.session.SessionSummary;
import com.pubbge.liharness.session.Sessions;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内核提供的 {@link Sessions}。每次操作都取服务表里当前生效的 {@link SessionStore}，换了存储插件不需要重启；
 * 加载过的会话缓存在内存中，存储变化时清空缓存。
 */
public final class EventSourcedSessions implements Sessions {

    private final ServiceRegistry services;
    private final EventBus events;
    private final Clock clock;
    private final Map<String, EventSourcedSession> loaded = new ConcurrentHashMap<>();
    private SessionStore loadedFrom;

    public EventSourcedSessions(ServiceRegistry services, EventBus events, Clock clock) {
        this.services = services;
        this.events = events;
        this.clock = clock;
    }

    @Override
    public Session create() {
        return open(new SessionInfo(UUID.randomUUID().toString(), null, Instant.now(clock)));
    }

    @Override
    public Session createChild(String parentId) {
        return open(new SessionInfo(UUID.randomUUID().toString(), parentId, Instant.now(clock)));
    }

    @Override
    public Optional<Session> find(String id) {
        return Optional.ofNullable(load(id));
    }

    @Override
    public List<SessionSummary> list() {
        SessionStore store = store();
        return store.list().stream()
            .filter(info -> info.parentId() == null)
            .map(info -> load(info.id()))
            .filter(session -> session != null)
            .map(EventSourcedSession::summary)
            .sorted(Comparator.comparing(SessionSummary::updatedAt).reversed())
            .toList();
    }

    @Override
    public void delete(String id) {
        SessionStore store = store();
        for (SessionInfo info : store.list()) {
            if (id.equals(info.parentId())) {
                delete(info.id());
            }
        }
        store.delete(id);
        loaded.remove(id);
    }

    private Session open(SessionInfo info) {
        SessionStore store = store();
        store.create(info);
        EventSourcedSession session = new EventSourcedSession(info, List.of(), store, events, clock);
        loaded.put(info.id(), session);
        return session;
    }

    private EventSourcedSession load(String id) {
        SessionStore store = store();
        EventSourcedSession cached = loaded.get(id);
        if (cached != null) {
            return cached;
        }
        return store.list().stream()
            .filter(info -> info.id().equals(id))
            .findFirst()
            .map(info -> loaded.computeIfAbsent(id,
                key -> new EventSourcedSession(info, store.load(id), store, events, clock)))
            .orElse(null);
    }

    private synchronized SessionStore store() {
        SessionStore store = services.find(SessionStore.class)
            .orElseThrow(() -> new IllegalStateException("没有可用的会话存储，请启用一个会话存储插件"));
        if (store != loadedFrom) {
            loaded.clear();
            loadedFrom = store;
        }
        return store;
    }
}
