package com.pubbge.liharness.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.util.List;
import java.util.Optional;

/** 汇总所有已注册的模型服务商，把 {@link ModelId} 解析成可调用的模型。由内核提供。 */
public interface ModelCatalog {

    List<ModelProvider> providers();

    /**
     * 当前使用的模型：settings.yaml 中的 defaultModel；它不可用时依次尝试其他可用服务商的模型，Mock 排在最后。
     *
     * @throws ConfigurationException 没有任何可用的模型
     */
    ModelId defaultModel();

    /** 配置的默认模型为什么不能用，例如缺少 API Key；可以用时为 empty。 */
    Optional<String> configurationProblem();

    /**
     * @throws ConfigurationException 服务商或模型不存在，或服务商不可用
     */
    ResolvedModel resolve(ModelId id);
}
