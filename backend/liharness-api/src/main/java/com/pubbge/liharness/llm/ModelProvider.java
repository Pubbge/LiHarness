package com.pubbge.liharness.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.Extension;
import java.util.List;
import java.util.Optional;

/** 一个模型服务商。{@link #name()} 即 {@link ModelId#provider()}。 */
public interface ModelProvider extends Extension {

    String displayName();

    List<ModelInfo> models();

    /** 不能调用的原因，例如还没有填写 API Key；可以调用时为 empty。 */
    Optional<String> unavailableReason();

    /**
     * @throws ConfigurationException 模型不存在或服务商不可用
     */
    ChatModel open(String model);
}
