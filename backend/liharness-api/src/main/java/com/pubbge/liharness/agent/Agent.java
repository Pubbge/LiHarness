package com.pubbge.liharness.agent;

import com.pubbge.liharness.kernel.Extension;

/**
 * 可以在会话中选用的 Agent。名字全局唯一。
 *
 * <p>实现必须线程安全：同一实例会同时服务多个会话。每次运行的状态都应放在 {@link #run} 的局部变量里。
 */
public interface Agent extends Extension {

    /** 给界面看的一句话说明。 */
    String description();

    /**
     * 在 {@link AgentRun#session()} 中跑一个回合，过程以事件形式追加到会话日志。
     *
     * <p>抛出的异常会让回合以 FAILED 结束；取消时应抛出 {@link com.pubbge.liharness.cancel.CancelledException}。
     */
    void run(AgentRun run);
}
