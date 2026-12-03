package com.pubbge.liharness.plugins.prompt;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.time.Clock;

/** 登记系统提示词的基础段落：身份与规则、运行环境、当前 Agent 的角色说明。 */
public final class BasePromptPlugin implements Plugin {

    @Override
    public String id() {
        return "base-prompt";
    }

    @Override
    public String description() {
        return "系统提示词的基础段落";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.PROMPT_SECTION, new IdentitySection());
        context.register(ExtensionPoints.PROMPT_SECTION, new EnvironmentSection(Clock.systemDefaultZone()));
        context.register(ExtensionPoints.PROMPT_SECTION, new InstructionsSection());
    }
}
