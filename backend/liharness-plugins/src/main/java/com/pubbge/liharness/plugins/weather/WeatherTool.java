package com.pubbge.liharness.plugins.weather;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;

/** 按城市名生成稳定的演示天气：同一个城市每次结果相同。 */
final class WeatherTool implements Tool {

    private static final String[] SKIES = {"晴", "多云", "阴", "小雨"};

    @Override
    public String name() {
        return "get_weather";
    }

    @Override
    public String description() {
        return "查询指定城市的天气（演示数据，并非真实天气）。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"city":{"type":"string","description":"城市名，例如 北京"}},"required":["city"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        String city = arguments.string("city").strip();
        int seed = Math.abs(city.hashCode());
        return ToolResult.ok(city + " " + SKIES[seed % SKIES.length] + "，" + (18 + seed % 15) + "℃，湿度 "
            + (40 + seed % 40) + "%（演示数据）");
    }
}
