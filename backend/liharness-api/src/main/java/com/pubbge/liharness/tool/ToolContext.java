package com.pubbge.liharness.tool;

import com.pubbge.liharness.agent.AgentResult;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.session.Session;
import java.nio.file.Path;

/** 一次工具调用的运行环境。 */
public interface ToolContext {

    /** 发起调用的会话。拦截器可以向其中追加审批、拦截等事件。 */
    Session session();

    String turnId();

    /** 这次工具调用的 id，对应模型给出的 {@code ToolCall#id()}。 */
    String callId();

    /** 当前工作区。文件类工具把相对路径解析到这里，且不得访问它之外的路径。 */
    Path workspace();

    CancellationToken cancel();

    /** 报告进度，界面上会实时显示。耗时较长的工具应当定期调用。 */
    void progress(String message);

    /**
     * 把任务委派给另一个 Agent，在子会话中执行并等待结果。
     *
     * @throws IllegalArgumentException 没有这个 Agent
     */
    AgentResult delegate(String agent, String input);
}
