package com.pubbge.liharness.plugins.calculator;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记 calculator 工具。 */
public final class CalculatorPlugin implements Plugin {

    @Override
    public String id() {
        return "calculator";
    }

    @Override
    public String description() {
        return "让模型精确计算四则运算";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.TOOL, new CalculatorTool());
    }
}
