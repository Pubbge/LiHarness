package com.pubbge.liharness.session;

import java.util.List;

/**
 * 会话的持久化，以服务的形式由插件提供。只负责存取，不负责发布和投影。
 *
 * <p>实现必须线程安全，并保证同一会话的记录按追加顺序读回。
 */
public interface SessionStore {

    void create(SessionInfo info);

    void append(SessionEntry entry);

    List<SessionInfo> list();

    /** 会话不存在时返回空列表。 */
    List<SessionEntry> load(String sessionId);

    void delete(String sessionId);
}
