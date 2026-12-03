package com.pubbge.liharness.plugins.openai;

import java.util.List;

/**
 * OpenAI 兼容服务商的配置。API Key 不在这里，由 {@link Provider#apiKeyEnv()} 指定的环境变量提供。
 *
 * @param reasoningEffort 推理强度：minimal、low、medium、high；为空时请求里不带这个字段
 */
public record OpenAiSettings(String reasoningEffort, List<Provider> providers) {

    /** 预置的服务商，设置好环境变量就能用。 */
    public static final OpenAiSettings PRESET = new OpenAiSettings(null, List.of(
        new Provider("deepseek", "DeepSeek", "https://api.deepseek.com", null, true, "DEEPSEEK_API_KEY",
            List.of("deepseek-chat", "deepseek-reasoner")),
        new Provider("glm", "GLM", "https://open.bigmodel.cn/api/paas/v4", null, true, "GLM_API_KEY",
            List.of("glm-4.6"))));

    public OpenAiSettings {
        providers = providers == null ? List.of() : List.copyOf(providers);
        reasoningEffort = reasoningEffort == null || reasoningEffort.isBlank() ? null : reasoningEffort.strip();
    }

    /**
     * @param id          即 {@code ModelId} 的服务商部分，只能包含字母、数字、短横线和下划线
     * @param baseUrl     接口根地址，版本前缀（如 /v1）写在这里
     * @param endpoint    拼在 baseUrl 之后的路径，为空时是 {@code /chat/completions}
     * @param requiresKey 为 null 时视为需要
     * @param apiKeyEnv   凭据文件中没有 Key 时读取的环境变量，可以为 null
     */
    public record Provider(String id, String name, String baseUrl, String endpoint, Boolean requiresKey,
            String apiKeyEnv, List<String> models) {

        public static final String DEFAULT_ENDPOINT = "/chat/completions";

        public Provider {
            models = models == null ? List.of() : List.copyOf(models);
        }

        public String displayName() {
            return name == null || name.isBlank() ? id : name;
        }

        public boolean keyRequired() {
            return requiresKey == null || requiresKey;
        }

        public String endpointPath() {
            return endpoint == null || endpoint.isBlank() ? DEFAULT_ENDPOINT : endpoint.strip();
        }
    }
}
