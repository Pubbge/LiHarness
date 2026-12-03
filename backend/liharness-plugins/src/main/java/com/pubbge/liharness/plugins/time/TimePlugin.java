package com.pubbge.liharness.plugins.time;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.time.Clock;

/** 登记 {@code get_time} 工具。 */
public final class TimePlugin implements Plugin {

    @Override
    public String id() {
        return "time";
    }

    @Override
    public String description() {
        return "让模型查询当前时间";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new CurrentTimeTool(Clock.systemDefaultZone()));
    }
}
