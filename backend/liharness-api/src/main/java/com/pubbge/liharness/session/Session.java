package com.pubbge.liharness.session;

import com.pubbge.liharness.llm.Message;
import java.util.List;

/** 一个会话。线程安全；同一时刻只应有一个回合在追加事件。 */
public interface Session {

    SessionInfo info();

    /** 全部记录的快照。 */
    List<SessionEntry> entries();

    /**
     * 追加一条事件：先持久化，再以 {@link SessionEntry} 发布到事件总线。
     *
     * @param agent 产生事件的 Agent 名；用户消息传 null
     */
    SessionEntry append(SessionEvent event, String agent);

    /** 发布一条实时进度，不持久化。 */
    void publish(LiveUpdate update);

    /**
     * 由会话日志投影出的模型消息。保证每个工具调用都有对应的结果：
     * 回合中途结束时，未执行的调用会补上一条"未执行"的错误结果。
     */
    List<Message> messages();
}
