package com.pubbge.liharness.agent;

import com.pubbge.liharness.kernel.Extension;
import java.util.Set;

/**
 * 可以在会话中选用、也可以被其他 Agent 委派的 Agent。名字全局唯一。
 *
 * <p>实现必须线程安全：同一实例会同时服务多个会话。每次运行的状态都应放在 {@link #run} 的局部变量里。
 */
public interface Agent extends Extension {

    /** 给界面和委派方看的一句话说明。 */
    String description();

    /**
     * 运行时会委派的其他 Agent。只用于运行前检查和界面提示：缺少任何一个时，回合不会开始。
     * 它不影响插件的启停，Agent 之间不形成生命周期上的依赖。
     */
    default Set<String> dependsOn() {
        return Set.of();
    }

    /**
     * 在 {@link AgentRun#session()} 中跑一个回合，过程以事件形式追加到会话日志。
     *
     * <p>抛出的异常会让回合以 FAILED 结束；取消时应抛出 {@link com.pubbge.liharness.cancel.CancelledException}。
     */
    void run(AgentRun run);
}
