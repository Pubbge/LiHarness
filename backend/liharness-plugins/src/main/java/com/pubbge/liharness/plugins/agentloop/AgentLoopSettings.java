package com.pubbge.liharness.plugins.agentloop;

/**
 * agent-loop 插件的配置。
 *
 * @param defaultMaxSteps 单回合最多调用模型的次数
 */
record AgentLoopSettings(Integer defaultMaxSteps) {

    static final int MAX_STEPS = 50;

    int maxSteps() {
        return defaultMaxSteps == null || defaultMaxSteps <= 0 ? MAX_STEPS : defaultMaxSteps;
    }
}
