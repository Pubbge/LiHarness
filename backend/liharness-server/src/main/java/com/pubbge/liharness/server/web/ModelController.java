package com.pubbge.liharness.server.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.plugins.openai.OpenAiPlugin;
import com.pubbge.liharness.plugins.openai.OpenAiSettings;
import com.pubbge.liharness.runtime.Harness;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模型设置：服务商的增删改、当前模型、推理强度、测试连接。服务商配置保存在 {@code plugins.openai}，
 * API Key 保存在凭据文件中，任何接口都不会返回 Key 本身。每个修改接口都返回最新的 {@link Overview}。
 */
@RestController
@RequestMapping("/api/models")
class ModelController {

    private static final Set<String> EFFORTS = Set.of("minimal", "low", "medium", "high");

    private final Harness harness;
    private final PluginConfigEditor editor;
    private final ObjectMapper mapper;

    ModelController(Harness harness, PluginConfigEditor editor, ObjectMapper mapper) {
        this.harness = harness;
        this.editor = editor;
        this.mapper = mapper;
    }

    @GetMapping
    Overview overview() {
        OpenAiSettings settings = openAi();
        String current = null;
        String label = null;
        try {
            ModelId id = harness.models().defaultModel();
            current = id.toString();
            label = harness.models().providers().stream().filter(p -> p.name().equals(id.provider())).findFirst()
                .map(p -> p.displayName() + " · " + id.model()).orElse(current);
        } catch (RuntimeException e) {
            // 没有任何可用模型，current 留空，problem 中说明原因
        }
        List<ProviderView> providers = new ArrayList<>();
        for (OpenAiSettings.Provider p : settings.providers()) {
            providers.add(new ProviderView(p.id(), p.displayName(), p.baseUrl(), p.endpointPath(), p.models(),
                p.visionModels() == null ? List.of() : p.visionModels(), keySource(p), p.keyRequired(), true));
        }
        harness.models().providers().stream().filter(p -> settings.providers().stream().noneMatch(s -> s.id().equals(p.name())))
            .forEach(p -> providers.add(new ProviderView(p.name(), p.displayName(), null, null,
                p.models().stream().map(ModelInfo::name).toList(), List.of(), "NOT_REQUIRED", false, false)));
        String problem = harness.models().configurationProblem().orElse(current == null ? "没有可用的模型" : null);
        return new Overview(current, label, problem, providers, settings.reasoningEffort(),
            harness.settings().path().toString(), harness.credentials().path().toString());
    }

    @PutMapping("/current")
    Overview select(@RequestBody Selection request) {
        ModelId id = ModelId.parse(request.model());
        ModelProvider provider = harness.models().providers().stream().filter(p -> p.name().equals(id.provider())).findFirst()
            .orElseThrow(() -> new IllegalArgumentException("没有名为 " + id.provider() + " 的服务商"));
        if (provider.models().stream().noneMatch(m -> m.name().equals(id.model()))) {
            throw new IllegalArgumentException(provider.displayName() + " 下没有模型 " + id.model());
        }
        harness.settings().writeDefaultModel(id.toString());
        return overview();
    }

    @PutMapping("/reasoning-effort")
    Overview reasoningEffort(@RequestBody Effort request) {
        String effort = request.effort() == null || request.effort().isBlank() ? null : request.effort().strip();
        if (effort != null && !EFFORTS.contains(effort)) {
            throw new BadRequestException("推理强度只能是 minimal、low、medium、high 或留空");
        }
        editor.update(OpenAiPlugin.ID, config -> {
            ensureProviders(config);
            if (effort == null) {
                config.remove("reasoningEffort");
            } else {
                config.put("reasoningEffort", effort);
            }
        });
        return overview();
    }

    /** 添加或修改服务商。apiKey 为空表示不修改已保存的 Key。 */
    @PutMapping("/providers/{id}")
    Overview saveProvider(@PathVariable String id, @RequestBody ProviderForm form) {
        if (!id.matches("[A-Za-z0-9_-]+")) {
            throw new BadRequestException("服务商 id 只能包含字母、数字、短横线和下划线");
        }
        if (form.baseUrl() == null || form.baseUrl().isBlank()) {
            throw new BadRequestException("请填写接口地址");
        }
        List<String> models = form.models() == null ? List.of()
            : form.models().stream().map(String::strip).filter(m -> !m.isEmpty()).distinct().toList();
        if (models.isEmpty()) {
            throw new BadRequestException("至少填写一个模型");
        }
        if (harness.models().providers().stream().anyMatch(p -> p.name().equals(id))
                && openAi().providers().stream().noneMatch(p -> p.id().equals(id))) {
            throw new BadRequestException("服务商 " + id + " 是内置的，不能修改");
        }
        if (form.apiKey() != null && !form.apiKey().isBlank()) {
            harness.credentials().save(OpenAiPlugin.credentialKey(id), form.apiKey().strip());
        }
        OpenAiSettings.Provider existing = openAi().providers().stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
        OpenAiSettings.Provider provider = new OpenAiSettings.Provider(id,
            form.name() == null || form.name().isBlank() ? id : form.name().strip(), form.baseUrl().strip(),
            form.endpoint() == null || form.endpoint().isBlank() ? null : form.endpoint().strip(),
            form.requiresKey(), existing == null ? null : existing.apiKeyEnv(), models, visionModels(form, existing, models));
        writeProviders(list -> {
            int index = list.indexOf(existing);
            if (index >= 0) {
                list.set(index, provider);
            } else {
                list.add(provider);
            }
        });
        if (harness.settings().read().defaultModel() == null) {
            harness.models().providers().stream().filter(p -> p.name().equals(id) && p.unavailableReason().isEmpty())
                .findFirst().ifPresent(p -> harness.settings().writeDefaultModel(id + "/" + models.get(0)));
        }
        return overview();
    }

    @DeleteMapping("/providers/{id}")
    Overview deleteProvider(@PathVariable String id) {
        writeProviders(list -> list.removeIf(p -> p.id().equals(id)));
        harness.credentials().remove(OpenAiPlugin.credentialKey(id));
        String current = harness.settings().read().defaultModel();
        if (current != null && current.startsWith(id + "/")) {
            harness.settings().writeDefaultModel(null);
        }
        return overview();
    }

    /** 发一条很短的请求，确认地址、Key 和模型名都对。不传 model 时测试当前模型。 */
    @PostMapping("/test")
    TestResult test(@RequestBody(required = false) Selection request) {
        ModelId id = request == null || request.model() == null ? harness.models().defaultModel() : ModelId.parse(request.model());
        ResolvedModel model = harness.models().resolve(id);
        long start = System.nanoTime();
        String reply = model.model().stream(new ChatRequest("", List.of(Message.user("ping")), List.of(), 16),
            CancellationToken.NONE).collect(chunk -> { }).text();
        long millis = (System.nanoTime() - start) / 1_000_000;
        return new TestResult(true, "连接成功，用时 " + millis + " 毫秒" + (reply.isBlank() ? "" : "，模型回复：" + abbreviate(reply)), millis);
    }

    /** 表单没带 visionModels 时沿用原来的设置；只保留仍在模型列表里的。 */
    private static List<String> visionModels(ProviderForm form, OpenAiSettings.Provider existing, List<String> models) {
        List<String> requested = form.visionModels() != null ? form.visionModels()
            : existing == null || existing.visionModels() == null ? List.of() : existing.visionModels();
        List<String> kept = requested.stream().map(String::strip).filter(models::contains).distinct().toList();
        return kept.isEmpty() ? null : kept;
    }

    private OpenAiSettings openAi() {
        Map<String, Object> config = editor.read(OpenAiPlugin.ID);
        return config.isEmpty() ? OpenAiSettings.PRESET : mapper.convertValue(config, OpenAiSettings.class);
    }

    private void writeProviders(Consumer<List<OpenAiSettings.Provider>> change) {
        List<OpenAiSettings.Provider> providers = new ArrayList<>(openAi().providers());
        change.accept(providers);
        editor.update(OpenAiPlugin.ID, config -> config.put("providers", providers.stream().map(this::toMap).toList()));
    }

    /** 配置节为空时插件使用预置服务商；写入其他字段前先把预置服务商写进去，避免它们消失。 */
    private void ensureProviders(Map<String, Object> config) {
        if (!config.containsKey("providers")) {
            config.put("providers", OpenAiSettings.PRESET.providers().stream().map(this::toMap).toList());
        }
    }

    /** 转成写入 settings.yaml 的 Map，去掉为空的字段，让文件保持简洁。 */
    private Map<String, Object> toMap(OpenAiSettings.Provider provider) {
        Map<String, Object> map = new LinkedHashMap<>();
        Map<?, ?> fields = mapper.convertValue(provider, Map.class);
        fields.forEach((key, value) -> {
            if (value != null) {
                map.put(String.valueOf(key), value);
            }
        });
        return map;
    }

    private String keySource(OpenAiSettings.Provider provider) {
        if (harness.credentials().find(OpenAiPlugin.credentialKey(provider.id())).isPresent()) {
            return "SAVED";
        }
        if (provider.apiKeyEnv() != null && Optional.ofNullable(System.getenv(provider.apiKeyEnv())).filter(k -> !k.isBlank()).isPresent()) {
            return "ENV";
        }
        return provider.keyRequired() ? "MISSING" : "NOT_REQUIRED";
    }

    private static String abbreviate(String text) {
        String line = text.strip();
        return line.length() > 40 ? line.substring(0, 40) + "…" : line;
    }

    /**
     * @param currentModel    当前使用的 {@code 服务商/模型}
     * @param problem         配置的默认模型不能用的原因，可以用时为 null
     * @param reasoningEffort 推理强度，为 null 表示不在请求中携带
     */
    record Overview(String currentModel, String currentLabel, String problem, List<ProviderView> providers,
            String reasoningEffort, String settingsFile, String credentialsFile) {
    }

    /**
     * @param keySource SAVED、ENV、NOT_REQUIRED、MISSING 之一
     * @param editable  内置服务商（如 Mock）不能在界面上修改
     */
    /**
     * @param visionModels models 中能看图的模型
     */
    record ProviderView(String id, String name, String baseUrl, String endpoint, List<String> models,
            List<String> visionModels, String keySource, boolean requiresKey, boolean editable) {
    }

    /**
     * @param visionModels 能看图的模型，必须在 models 里；为 null 表示不修改
     */
    record ProviderForm(String name, String baseUrl, String endpoint, List<String> models, String apiKey,
            Boolean requiresKey, List<String> visionModels) {
    }

    record Selection(String model) {
    }

    record Effort(String effort) {
    }

    record TestResult(boolean ok, String message, long latencyMs) {
    }
}
