package com.pubbge.liharness.kernel;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.tool.Tool;

/** 内核定义的扩展点。 */
public final class ExtensionPoints {

    /** 模型服务商。名字即 {@code ModelId} 的服务商部分。 */
    public static final ExtensionPoint<ModelProvider> MODEL_PROVIDER =
        ExtensionPoint.of("model-provider", ModelProvider.class);

    /** 提供给模型调用的工具。 */
    public static final ExtensionPoint<Tool> TOOL = ExtensionPoint.of("tool", Tool.class);

    /** 观测面板的数据来源。 */
    public static final ExtensionPoint<Inspector> INSPECTOR = ExtensionPoint.of("inspector", Inspector.class);

    /** 可以在会话中选用的 Agent。 */
    public static final ExtensionPoint<Agent> AGENT = ExtensionPoint.of("agent", Agent.class);

    private ExtensionPoints() {
    }
}
