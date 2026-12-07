package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.Credentials;
import com.pubbge.liharness.llm.ChatModel;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/** 一个兼容 OpenAI 接口的服务商。API Key 每次 {@link #open} 时现取，用户更新 Key 后无需重新加载插件。 */
final class OpenAiCompatibleProvider implements ModelProvider {

    static final int CONTEXT_WINDOW = 128_000;
    static final int MAX_OUTPUT_TOKENS = 8_192;

    private final OpenAiSettings.Provider settings;
    private final String reasoningEffort;
    private final Credentials credentials;
    private final Function<String, String> environment;
    private final HttpClient http;
    private final IdleWatch idleWatch;

    OpenAiCompatibleProvider(OpenAiSettings.Provider settings, String reasoningEffort, Credentials credentials,
            Function<String, String> environment, HttpClient http, IdleWatch idleWatch) {
        this.settings = settings;
        this.reasoningEffort = reasoningEffort;
        this.credentials = credentials;
        this.environment = environment;
        this.http = http;
        this.idleWatch = idleWatch;
    }

    @Override
    public String name() {
        return settings.id();
    }

    @Override
    public String displayName() {
        return settings.displayName();
    }

    @Override
    public List<ModelInfo> models() {
        return settings.models().stream()
            .map(model -> new ModelInfo(model, model, CONTEXT_WINDOW, MAX_OUTPUT_TOKENS))
            .toList();
    }

    @Override
    public Optional<String> unavailableReason() {
        try {
            endpoint();
        } catch (ConfigurationException e) {
            return Optional.of(e.getMessage());
        }
        if (settings.keyRequired() && apiKey().isEmpty()) {
            return Optional.of("还没有填写 API Key");
        }
        if (settings.models().isEmpty()) {
            return Optional.of("还没有填写模型");
        }
        return Optional.empty();
    }

    @Override
    public ChatModel open(String model) {
        unavailableReason().ifPresent(reason -> {
            throw new ConfigurationException(displayName() + "：" + reason);
        });
        if (!settings.models().contains(model)) {
            throw new ConfigurationException(displayName() + " 下没有模型 " + model);
        }
        return new OpenAiChatModel(http, endpoint(), apiKey().orElse(null), model, settings.supportsImages(model),
            reasoningEffort, idleWatch);
    }

    /** API Key：先找凭据文件，再找环境变量。 */
    Optional<String> apiKey() {
        Optional<String> saved = credentials.find(OpenAiPlugin.credentialKey(settings.id()));
        if (saved.isPresent() || settings.apiKeyEnv() == null) {
            return saved;
        }
        return Optional.ofNullable(environment.apply(settings.apiKeyEnv())).filter(key -> !key.isBlank());
    }

    /** baseUrl 与 endpoint 拼成的请求地址；baseUrl 已经以 endpoint 结尾时不重复拼接。 */
    URI endpoint() {
        String base = settings.baseUrl() == null ? "" : settings.baseUrl().strip().replaceAll("/+$", "");
        String path = settings.endpointPath();
        String url = base.endsWith(path) ? base : base + (path.startsWith("/") ? path : "/" + path);
        try {
            URI uri = URI.create(url);
            if (uri.getHost() == null || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
                throw new IllegalArgumentException();
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("接口地址要以 http:// 或 https:// 开头：" + settings.baseUrl());
        }
    }
}
