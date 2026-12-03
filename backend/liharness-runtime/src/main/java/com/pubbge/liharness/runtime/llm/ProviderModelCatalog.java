package com.pubbge.liharness.runtime.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.llm.ResolvedModel;
import com.pubbge.liharness.runtime.config.SettingsFile;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** 内核提供的 {@link ModelCatalog}，汇总 {@code MODEL_PROVIDER} 扩展点上的全部服务商。 */
public final class ProviderModelCatalog implements ModelCatalog {

    /** 不联网的演示服务商。只在没有其他可用模型时作为兜底。 */
    static final String FALLBACK_PROVIDER = "mock";

    private final Extensions<ModelProvider> providers;
    private final SettingsFile settings;

    public ProviderModelCatalog(Extensions<ModelProvider> providers, SettingsFile settings) {
        this.providers = providers;
        this.settings = settings;
    }

    @Override
    public List<ModelProvider> providers() {
        return providers.all();
    }

    @Override
    public ModelId defaultModel() {
        Optional<ModelId> configured = configured().filter(id -> problemWith(id).isEmpty());
        if (configured.isPresent()) {
            return configured.get();
        }
        return providers.all().stream()
            .filter(p -> p.unavailableReason().isEmpty() && !p.models().isEmpty())
            .sorted(Comparator.comparing(p -> p.name().equals(FALLBACK_PROVIDER)))
            .findFirst()
            .map(p -> new ModelId(p.name(), p.models().get(0).name()))
            .orElseThrow(() -> new ConfigurationException("没有可用的模型，请在设置中添加模型服务商"));
    }

    @Override
    public Optional<String> configurationProblem() {
        return configured().flatMap(this::problemWith);
    }

    @Override
    public ResolvedModel resolve(ModelId id) {
        problemWith(id).ifPresent(problem -> {
            throw new ConfigurationException(problem);
        });
        ModelProvider provider = providers.find(id.provider()).orElseThrow();
        ModelInfo info = provider.models().stream().filter(m -> m.name().equals(id.model())).findFirst().orElseThrow();
        return new ResolvedModel(id, info, provider.open(id.model()));
    }

    private Optional<ModelId> configured() {
        String text = settings.read().defaultModel();
        if (text == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(ModelId.parse(text));
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("settings.yaml 中的 defaultModel 写法不对：" + e.getMessage());
        }
    }

    private Optional<String> problemWith(ModelId id) {
        Optional<ModelProvider> provider = providers.find(id.provider());
        if (provider.isEmpty()) {
            return Optional.of("没有名为 " + id.provider() + " 的模型服务商");
        }
        Optional<String> unavailable = provider.get().unavailableReason();
        if (unavailable.isPresent()) {
            return Optional.of(provider.get().displayName() + "：" + unavailable.get());
        }
        boolean known = provider.get().models().stream().anyMatch(m -> m.name().equals(id.model()));
        return known ? Optional.empty() : Optional.of(provider.get().displayName() + " 下没有模型 " + id.model());
    }
}
