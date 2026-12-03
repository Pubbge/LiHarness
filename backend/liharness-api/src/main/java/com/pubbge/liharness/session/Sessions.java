package com.pubbge.liharness.session;

import java.util.List;
import java.util.Optional;

/** 会话的入口。由内核提供，底层存储由 {@link SessionStore} 服务决定。 */
public interface Sessions {

    Session create();

    Session createChild(String parentId);

    Optional<Session> find(String id);

    /** 顶层会话，按最近更新时间从新到旧排列。子会话不在其中。 */
    List<SessionSummary> list();

    /** 删除会话及其全部子会话。会话不存在时无效果。 */
    void delete(String id);
}
