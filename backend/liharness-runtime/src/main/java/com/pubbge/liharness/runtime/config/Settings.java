package com.pubbge.liharness.runtime.config;

import java.util.Map;
import java.util.Set;

/**
 * settings.yaml 的内容。
 *
 * @param defaultModel    {@code 服务商/模型}，可以为 null
 * @param disabledPlugins 被用户停用的插件 id
 * @param plugins         插件 id 到其配置节的映射
 */
public record Settings(String defaultModel, Set<String> disabledPlugins, Map<String, Map<String, Object>> plugins) {

    public static final Settings EMPTY = new Settings(null, Set.of(), Map.of());

    public Settings {
        disabledPlugins = disabledPlugins == null ? Set.of() : Set.copyOf(disabledPlugins);
        plugins = plugins == null ? Map.of() : Map.copyOf(plugins);
    }

    /** 某个插件的配置节；没有时为空 Map。 */
    public Map<String, Object> plugin(String id) {
        return plugins.getOrDefault(id, Map.of());
    }
}
