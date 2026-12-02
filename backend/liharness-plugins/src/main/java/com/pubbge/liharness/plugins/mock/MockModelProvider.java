package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import java.util.List;
import java.util.Optional;

/** 只有一个模型 {@code mock/echo} 的服务商，永远可用。 */
public final class MockModelProvider implements ModelProvider {

    static final ModelInfo ECHO = new ModelInfo("echo", "Mock 演示", 128_000, 8_192);

    @Override
    public String name() {
        return "mock";
    }

    @Override
    public String displayName() {
        return "Mock（不联网）";
    }

    @Override
    public List<ModelInfo> models() {
        return List.of(ECHO);
    }

    @Override
    public Optional<String> unavailableReason() {
        return Optional.empty();
    }

    @Override
    public ChatModel open(String model) {
        if (!ECHO.name().equals(model)) {
            throw new ConfigurationException("Mock 只有模型 " + ECHO.name());
        }
        return new MockChatModel();
    }
}
