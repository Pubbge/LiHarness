package com.pubbge.liharness.agent;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.TurnOutcome;
import java.nio.file.Path;
import java.util.List;

/**
 * 一次 Agent 运行的上下文，由内核创建。编排型 Agent 通过它调用其他 Agent，每次调用都在独立的子会话中进行。
 */
public interface AgentRun {

    String turnId();

    /** 本次运行所在的会话。用户输入已经作为第一条事件追加进去。 */
    Session session();

    String input();

    Path workspace();

    CancellationToken cancel();

    /**
     * 调用另一个 Agent 并等待它结束。它的中间过程留在子会话里，这里只拿到结果。
     * 子 Agent 失败时不抛异常，结果的 {@link AgentResult#outcome()} 说明原因。
     *
     * @throws IllegalArgumentException 没有这个 Agent
     * @throws com.pubbge.liharness.cancel.CancelledException 本次运行被取消
     */
    AgentResult delegate(String agent, String input);

    /**
     * 同 {@link #delegate(String, String)}，并要求对方按 outputType 的结构返回 JSON，解析成对象。
     * 解析失败时会让对方重试一次。
     *
     * @throws AgentException 子 Agent 没有成功结束，或重试后仍无法解析
     */
    <T> T delegate(String agent, String input, Class<T> outputType);

    /** 并行执行多个委派，全部结束后按传入顺序返回结果。 */
    List<AgentResult> parallel(List<Delegation> delegations);

    /** 以本 Agent 的名义写出最终回答，追加为一条助手消息。 */
    void reply(String text);

    /**
     * 说明本次运行没有正常完成的原因，例如达到最大步数。{@link #run} 正常返回而没有调用本方法时，结局为 COMPLETED。
     *
     * @param reason 展示给用户的说明
     */
    void endWith(TurnOutcome outcome, String reason);
}
