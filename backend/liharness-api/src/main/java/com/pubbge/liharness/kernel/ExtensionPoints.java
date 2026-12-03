package com.pubbge.liharness.kernel;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.guard.ContentGuard;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.observe.Inspector;
import com.pubbge.liharness.prompt.PromptSection;
import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolInterceptor;

/** 内核定义的扩展点。 */
public final class ExtensionPoints {

    /** 模型服务商。名字即 {@code ModelId} 的服务商部分。 */
    public static final ExtensionPoint<ModelProvider> MODEL_PROVIDER =
        ExtensionPoint.of("model-provider", ModelProvider.class);

    /** 提供给模型调用的工具。 */
    public static final ExtensionPoint<Tool> TOOL = ExtensionPoint.of("tool", Tool.class);

    /** 工具调用拦截器，按 {@link ToolInterceptor#order()} 从小到大串成链。 */
    public static final ExtensionPoint<ToolInterceptor> TOOL_INTERCEPTOR =
        ExtensionPoint.of("tool-interceptor", ToolInterceptor.class);

    /** 系统提示词段落，按 {@link PromptSection#order()} 从小到大拼接。 */
    public static final ExtensionPoint<PromptSection> PROMPT_SECTION =
        ExtensionPoint.of("prompt-section", PromptSection.class);

    /** 输入与输出的确定性检查。 */
    public static final ExtensionPoint<ContentGuard> CONTENT_GUARD =
        ExtensionPoint.of("content-guard", ContentGuard.class);

    /** 观测面板的数据来源。 */
    public static final ExtensionPoint<Inspector> INSPECTOR = ExtensionPoint.of("inspector", Inspector.class);

    /** 可以在会话中选用、也可以被其他 Agent 委派的 Agent。 */
    public static final ExtensionPoint<Agent> AGENT = ExtensionPoint.of("agent", Agent.class);

    private ExtensionPoints() {
    }
}
