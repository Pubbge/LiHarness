package com.pubbge.liharness.plugins.agentloop;

import java.util.List;

/**
 * agent-loop 插件的配置。
 *
 * @param defaultMaxSteps    角色文件未指定 maxSteps 时的单回合最大步数
 * @param profileDirectories 角色文件目录；为空时使用插件数据目录下的 {@code agents/}
 */
record AgentLoopSettings(Integer defaultMaxSteps, List<String> profileDirectories) {

    static final int MAX_STEPS = 50;

    int maxSteps() {
        return defaultMaxSteps == null || defaultMaxSteps <= 0 ? MAX_STEPS : defaultMaxSteps;
    }
}
