package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;

/** 登记一个不联网的服务商 {@code mock}，用于没有配置任何模型时试用，以及自动化测试。 */
public final class MockPlugin implements Plugin {

    @Override
    public String id() {
        return "mock";
    }

    @Override
    public String description() {
        return "不联网的演示模型";
    }

    @Override
    public void apply(PluginContext context) {
        context.register(ExtensionPoints.MODEL_PROVIDER, new MockModelProvider());
    }
}
