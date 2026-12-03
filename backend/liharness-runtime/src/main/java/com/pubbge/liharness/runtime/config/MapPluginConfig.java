package com.pubbge.liharness.runtime.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.kernel.Credentials;
import com.pubbge.liharness.kernel.PluginConfig;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 以 YAML 解析出的 Map 为数据源的 {@link PluginConfig}，按 record 的组件名绑定字段。 */
public final class MapPluginConfig implements PluginConfig {

    private static final ObjectMapper MAPPER = JsonMapper.builder()
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build();
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(credential|env):([^}]+)}");

    private final String pluginId;
    private final Map<String, Object> values;
    private final Credentials credentials;
    private final Function<String, String> environment;

    public MapPluginConfig(String pluginId, Map<String, Object> values, Credentials credentials,
                           Function<String, String> environment) {
        this.pluginId = pluginId;
        this.values = values == null ? Map.of() : values;
        this.credentials = credentials;
        this.environment = environment;
    }

    @Override
    public boolean isEmpty() {
        return values.isEmpty();
    }

    @Override
    public <T> T bind(Class<T> type) {
        try {
            return MAPPER.convertValue(values, type);
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("插件 " + pluginId + " 的配置格式不对：" + e.getMessage(), e);
        }
    }

    @Override
    public String resolve(String text) {
        if (text == null) {
            return null;
        }
        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(2).trim();
            boolean isCredential = matcher.group(1).equals("credential");
            String value = isCredential ? credentials.find(name).orElse(null) : environment.apply(name);
            if (value == null || value.isBlank()) {
                throw new ConfigurationException(isCredential ? "缺少凭据 " + name : "缺少环境变量 " + name);
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString();
    }
}
