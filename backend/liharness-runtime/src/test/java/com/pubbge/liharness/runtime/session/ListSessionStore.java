package com.pubbge.liharness.runtime.session;

import com.pubbge.liharness.session.SessionEntry;
import com.pubbge.liharness.session.SessionInfo;
import com.pubbge.liharness.session.SessionStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 测试用的内存存储。 */
public final class ListSessionStore implements SessionStore {

    private final Map<String, SessionInfo> infos = new LinkedHashMap<>();
    private final Map<String, List<SessionEntry>> entries = new LinkedHashMap<>();

    @Override
    public synchronized void create(SessionInfo info) {
        infos.put(info.id(), info);
        entries.put(info.id(), new ArrayList<>());
    }

    @Override
    public synchronized void append(SessionEntry entry) {
        entries.get(entry.sessionId()).add(entry);
    }

    @Override
    public synchronized List<SessionInfo> list() {
        return List.copyOf(infos.values());
    }

    @Override
    public synchronized List<SessionEntry> load(String sessionId) {
        return List.copyOf(entries.getOrDefault(sessionId, List.of()));
    }

    @Override
    public synchronized void delete(String sessionId) {
        infos.remove(sessionId);
        entries.remove(sessionId);
    }
}
