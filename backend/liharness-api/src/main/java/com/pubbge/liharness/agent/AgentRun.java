package com.pubbge.liharness.agent;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.TurnOutcome;
import java.nio.file.Path;

/** 一次 Agent 运行的上下文，由内核创建。 */
public interface AgentRun {

    String turnId();

    /** 本次运行所在的会话。用户输入已经作为第一条事件追加进去。 */
    Session session();

    String input();

    Path workspace();

    CancellationToken cancel();

    /**
     * 说明本次运行没有正常完成的原因，例如回答被截断。{@link Agent#run} 正常返回而没有调用本方法时，结局为 COMPLETED。
     *
     * @param reason 展示给用户的说明
     */
    void endWith(TurnOutcome outcome, String reason);
}
