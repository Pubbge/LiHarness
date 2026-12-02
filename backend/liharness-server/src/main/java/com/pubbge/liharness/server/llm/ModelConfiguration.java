package com.pubbge.liharness.server.llm;

import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.plugins.mock.MockModelProvider;
import com.pubbge.liharness.plugins.openai.OpenAiCompatibleProvider;
import com.pubbge.liharness.plugins.openai.OpenAiSettings;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 组装模型服务商：预置的 GLM 和不联网的 Mock。 */
@Configuration(proxyBeanMethods = false)
class ModelConfiguration {

    @Bean
    ModelCatalog modelCatalog(OpenAiProperties properties) {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        OpenAiSettings.Provider glm = new OpenAiSettings.Provider("glm", "GLM", properties.baseUrl(), null,
            true, "GLM_API_KEY", properties.models());
        return new ProviderModelCatalog(List.of(
            new OpenAiCompatibleProvider(glm, System::getenv, http),
            new MockModelProvider()));
    }
}
