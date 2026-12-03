package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.net.http.HttpClient;
import java.time.Duration;

/**
 * 为每个预置的服务商登记一个 {@link OpenAiCompatibleProvider}。
 * DeepSeek、通义、Kimi、GLM、Ollama 等兼容 OpenAI Chat Completions 接口的服务都走这里。
 */
public final class OpenAiPlugin implements Plugin {

    public static final String ID = "openai";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "接入兼容 OpenAI Chat Completions 接口的模型服务";
    }

    @Override
    public void apply(PluginContext context) {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        IdleWatch idleWatch = new IdleWatch();
        context.onDispose(idleWatch::close);
        for (OpenAiSettings.Provider provider : OpenAiSettings.PRESET.providers()) {
            context.register(ExtensionPoints.MODEL_PROVIDER,
                new OpenAiCompatibleProvider(provider, System::getenv, http, idleWatch));
        }
    }
}
