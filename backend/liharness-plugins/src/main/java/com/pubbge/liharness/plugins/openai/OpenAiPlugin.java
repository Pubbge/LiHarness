package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.kernel.Credentials;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;

/**
 * 为配置中的每个服务商登记一个 {@link OpenAiCompatibleProvider}。
 * DeepSeek、通义、Kimi、GLM、Ollama 等兼容 OpenAI Chat Completions 接口的服务都走这里。
 *
 * <p>还没有任何配置时使用 {@link OpenAiSettings#PRESET}。
 */
public final class OpenAiPlugin implements Plugin {

    public static final String ID = "openai";

    /** 凭据文件中服务商 API Key 的键。 */
    public static String credentialKey(String providerId) {
        return ID + "." + providerId;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String description() {
        return "接入兼容 OpenAI Chat Completions 接口的模型服务";
    }

    @Override
    public Set<Class<?>> requires() {
        return Set.of(Credentials.class);
    }

    @Override
    public void apply(PluginContext context) {
        OpenAiSettings settings = context.config().isEmpty() ? OpenAiSettings.PRESET : context.config().bind(OpenAiSettings.class);
        Credentials credentials = context.service(Credentials.class);
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        IdleWatch idleWatch = new IdleWatch();
        context.onDispose(idleWatch::close);
        for (OpenAiSettings.Provider provider : settings.providers()) {
            context.register(ExtensionPoints.MODEL_PROVIDER, new OpenAiCompatibleProvider(provider,
                settings.reasoningEffort(), credentials, System::getenv, http, idleWatch));
        }
    }
}
