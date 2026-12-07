package com.pubbge.liharness.plugins.agentloop;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.agent.AgentProfile;

/**
 * 用 {@link AgentLoop} 驱动一个角色。agent-loop 插件把它作为服务提供，其他插件可以用代码定义自己的角色
 * （例如 camera 插件的分析员），而不必放一个 md 文件到角色目录里。
 */
public interface AgentLoopFactory {

    Agent create(AgentProfile profile);
}
