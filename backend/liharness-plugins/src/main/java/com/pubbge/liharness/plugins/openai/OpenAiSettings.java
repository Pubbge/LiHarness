package com.pubbge.liharness.plugins.openai;

import java.util.List;

/**
 * openai 插件的配置，对应 settings.yaml 中的 {@code plugins.openai}。API Key 不在这里，保存在凭据文件的
 * {@code openai.<服务商 id>} 下，或者由 {@link Provider#apiKeyEnv()} 指定的环境变量提供。
 *
 * @param reasoningEffort 推理强度：minimal、low、medium、high；为空时请求里不带这个字段
 */
public record OpenAiSettings(String reasoningEffort, List<Provider> providers) {

    /** 首次启动、还没有任何配置时提供的服务商，填上 Key 就能用。 */
    public static final OpenAiSettings PRESET = new OpenAiSettings(null, List.of(
        new Provider("deepseek", "DeepSeek", "https://api.deepseek.com", null, true, "DEEPSEEK_API_KEY",
            List.of("deepseek-chat", "deepseek-reasoner"), null),
        new Provider("glm", "GLM", "https://open.bigmodel.cn/api/paas/v4", null, true, "GLM_API_KEY",
            List.of("glm-4.6"), null)));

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
     * @param visionModels models 中能看图的模型：用户上传的图片只发给它们，其他模型只收到图片的文件名和路径。
     *                     为 null 时都不能看图（多数 OpenAI 兼容接口收到图片会直接报错，所以默认不发）
     */
    public record Provider(String id, String name, String baseUrl, String endpoint, Boolean requiresKey,
            String apiKeyEnv, List<String> models, List<String> visionModels) {

        public static final String DEFAULT_ENDPOINT = "/chat/completions";

        public Provider {
            models = models == null ? List.of() : List.copyOf(models);
            visionModels = visionModels == null || visionModels.isEmpty() ? null : List.copyOf(visionModels);
        }

        public boolean supportsImages(String model) {
            return visionModels != null && visionModels.contains(model);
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
