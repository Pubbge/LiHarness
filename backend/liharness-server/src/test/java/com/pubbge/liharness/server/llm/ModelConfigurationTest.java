package com.pubbge.liharness.server.llm;

import static org.junit.jupiter.api.Assertions.*;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.plugins.mock.MockModelProvider;
import com.pubbge.liharness.plugins.openai.OpenAiCompatibleProvider;
import com.pubbge.liharness.plugins.openai.OpenAiSettings;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class ModelConfigurationTest {

    private static final OpenAiSettings.Provider GLM = new OpenAiSettings.Provider("glm", "GLM",
        "https://open.bigmodel.cn/api/paas/v4", null, true, "GLM_API_KEY", List.of("glm-4.6"));

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(OpenAiProperties.class)
    static class PropertiesConfiguration {
    }

    @Test
    void configurationRegistersGlmAndMock() {
        new ApplicationContextRunner()
            .withUserConfiguration(ModelConfiguration.class, PropertiesConfiguration.class)
            .withPropertyValues("liharness.openai.base-url=https://open.bigmodel.cn/api/paas/v4",
                "liharness.openai.models=glm-4.6")
            .run(context -> {
                assertNull(context.getStartupFailure());
                List<ModelProvider> providers = context.getBean(ModelCatalog.class).providers();
                assertEquals(List.of("glm", "mock"), providers.stream().map(ModelProvider::name).toList());
                assertEquals("glm-4.6", providers.get(0).models().get(0).name());
            });
    }

    @Test
    void missingKeyFallsBackToUsableMock() {
        ModelCatalog catalog = catalog(Map.of());
        assertEquals(new ModelId("mock", "echo"), catalog.defaultModel());
        var resolved = catalog.resolve(catalog.defaultModel());
        var response = resolved.model().stream(new ChatRequest("", List.of(Message.user("你好")),
            resolved.info().maxOutputTokens()), CancellationToken.NONE).collect(chunk -> {});
        assertTrue(response.text().startsWith("（Mock 模型）已收到：你好。"));
        assertThrows(ConfigurationException.class, () -> catalog.resolve(new ModelId("glm", "glm-4.6")));
    }

    @Test
    void configuredKeySelectsGlmWithoutMakingNetworkRequest() {
        ModelCatalog catalog = catalog(Map.of("GLM_API_KEY", "test-key"));
        assertEquals(new ModelId("glm", "glm-4.6"), catalog.defaultModel());
        assertNotNull(catalog.resolve(catalog.defaultModel()).model());
        assertThrows(ConfigurationException.class, () -> catalog.resolve(new ModelId("glm", "unknown")));
        assertThrows(ConfigurationException.class, () -> catalog.resolve(new ModelId("unknown", "echo")));
    }

    @Test
    void mockRemainsLastRegardlessOfProviderOrder() {
        List<ModelProvider> providers = catalog(Map.of("GLM_API_KEY", "test-key")).providers();
        var reversed = new ProviderModelCatalog(List.of(providers.get(1), providers.get(0)));
        assertEquals(new ModelId("glm", "glm-4.6"), reversed.defaultModel());
        assertThrows(ConfigurationException.class, () -> new ProviderModelCatalog(List.of()).defaultModel());
    }

    private static ModelCatalog catalog(Map<String, String> environment) {
        return new ProviderModelCatalog(List.of(
            new OpenAiCompatibleProvider(GLM, environment::get, HttpClient.newHttpClient()),
            new MockModelProvider()));
    }
}
