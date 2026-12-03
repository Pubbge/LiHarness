package com.pubbge.liharness.kernel;

import com.pubbge.liharness.llm.ModelProvider;

/** 内核定义的扩展点。 */
public final class ExtensionPoints {

    /** 模型服务商。名字即 {@code ModelId} 的服务商部分。 */
    public static final ExtensionPoint<ModelProvider> MODEL_PROVIDER =
        ExtensionPoint.of("model-provider", ModelProvider.class);

    private ExtensionPoints() {
    }
}
