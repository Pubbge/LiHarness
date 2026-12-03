package com.pubbge.liharness.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.util.List;

/** 汇总所有已注册的模型服务商，把 {@link ModelId} 解析成可调用的模型。由内核提供。 */
public interface ModelCatalog {

    List<ModelProvider> providers();

    /**
     * 当前使用的模型：第一个可用服务商的第一个模型，Mock 排在最后。
     *
     * @throws ConfigurationException 没有任何可用的模型
     */
    ModelId defaultModel();

    /**
     * @throws ConfigurationException 服务商或模型不存在，或服务商不可用
     */
    ResolvedModel resolve(ModelId id);
}
