package com.pubbge.liharness.tool;

import com.pubbge.liharness.cancel.CancelledException;

/**
 * 人工审批：工具在执行有风险的操作前请求用户批准，界面通过同一个服务回传用户的决定。
 * 由提供审批能力的插件以服务形式注册；需要审批的工具应当在 {@code requires()} 中声明它，
 * 这样审批能力不可用时，这些工具不会被注册。
 */
public interface ToolApprovals {

    /**
     * 请求用户批准，阻塞直到用户决定、超时或回合被取消。请求与决定都会作为事件写入会话。
     * 会话已被信任时立即返回 true。
     *
     * @param reason 为什么需要批准，会显示在审批卡片上
     * @return 批准时为 true；拒绝或超时为 false
     * @throws CancelledException 等待期间回合被取消
     */
    boolean request(ToolContext context, String toolName, String arguments, String reason);

    /**
     * 回传用户对一次审批请求的决定。
     *
     * @param trustSession 批准的同时信任该会话之后的全部工具调用，不再询问
     * @return 请求不存在或已结束时为 false
     */
    boolean resolve(String requestId, boolean approved, boolean trustSession);

    /** 撤销对会话的信任，之后的调用重新按规则审批。 */
    void revokeTrust(String sessionId);
}
