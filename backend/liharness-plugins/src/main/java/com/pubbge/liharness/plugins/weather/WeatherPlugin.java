package com.pubbge.liharness.plugins.weather;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记 get_weather 工具。返回的是演示数据，用来体验工具调用，不是真实天气。 */
public final class WeatherPlugin implements Plugin {

    @Override
    public String id() {
        return "weather";
    }

    @Override
    public String description() {
        return "查询城市天气（演示数据）";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new WeatherTool());
    }
}
