package com.pubbge.liharness.server.llm;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.llm.ModelInfo;
import com.pubbge.liharness.llm.ModelProvider;
import com.pubbge.liharness.llm.ResolvedModel;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** 汇总一组固定的服务商。 */
public final class ProviderModelCatalog implements ModelCatalog {

    /** 不联网的演示服务商。只在没有其他可用模型时作为兜底。 */
    static final String FALLBACK_PROVIDER = "mock";

    private final List<ModelProvider> providers;

    public ProviderModelCatalog(List<ModelProvider> providers) {
        this.providers = List.copyOf(providers);
    }

    @Override
    public List<ModelProvider> providers() {
        return providers;
    }

    @Override
    public ModelId defaultModel() {
        return providers.stream()
            .filter(p -> p.unavailableReason().isEmpty() && !p.models().isEmpty())
            .sorted(Comparator.comparing(p -> p.name().equals(FALLBACK_PROVIDER)))
            .findFirst()
            .map(p -> new ModelId(p.name(), p.models().get(0).name()))
            .orElseThrow(() -> new ConfigurationException("没有可用的模型"));
    }

    @Override
    public ResolvedModel resolve(ModelId id) {
        problemWith(id).ifPresent(problem -> {
            throw new ConfigurationException(problem);
        });
        ModelProvider provider = find(id.provider()).orElseThrow();
        ModelInfo info = provider.models().stream().filter(m -> m.name().equals(id.model())).findFirst().orElseThrow();
        return new ResolvedModel(id, info, provider.open(id.model()));
    }

    private Optional<ModelProvider> find(String name) {
        return providers.stream().filter(p -> p.name().equals(name)).findFirst();
    }

    private Optional<String> problemWith(ModelId id) {
        Optional<ModelProvider> provider = find(id.provider());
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
