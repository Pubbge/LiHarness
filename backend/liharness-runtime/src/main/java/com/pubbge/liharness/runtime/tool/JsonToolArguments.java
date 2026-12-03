package com.pubbge.liharness.runtime.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.tool.ToolArguments;
import java.util.Optional;

/**
 * 基于 JSON 对象的 {@link ToolArguments}。
 *
 * <p>为容忍模型的常见输出：数字参数接受写成字符串的整数，字符串参数接受数字和布尔值。
 */
final class JsonToolArguments implements ToolArguments {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String raw;
    private final JsonNode root;

    /**
     * @throws IllegalArgumentException raw 不是 JSON 对象
     */
    JsonToolArguments(String raw) {
        this.raw = raw;
        try {
            JsonNode parsed = MAPPER.readTree(raw == null || raw.isBlank() ? "{}" : raw);
            if (!parsed.isObject()) {
                throw new IllegalArgumentException("参数必须是 JSON 对象");
            }
            this.root = parsed;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("参数不是合法的 JSON：" + e.getOriginalMessage(), e);
        }
    }

    @Override
    public String raw() {
        return raw;
    }

    @Override
    public String string(String name) {
        return optionalString(name).orElseThrow(() -> new IllegalArgumentException("缺少参数 " + name));
    }

    @Override
    public Optional<String> optionalString(String name) {
        JsonNode node = root.get(name);
        if (node == null || node.isNull()) {
            return Optional.empty();
        }
        if (node.isValueNode()) {
            return Optional.of(node.asText());
        }
        throw new IllegalArgumentException("参数 " + name + " 应为字符串");
    }

    @Override
    public long integer(String name) {
        return optionalInteger(name).orElseThrow(() -> new IllegalArgumentException("缺少参数 " + name));
    }

    @Override
    public Optional<Long> optionalInteger(String name) {
        JsonNode node = root.get(name);
        if (node == null || node.isNull()) {
            return Optional.empty();
        }
        if (node.canConvertToLong() && node.isIntegralNumber()) {
            return Optional.of(node.asLong());
        }
        if (node.isTextual()) {
            try {
                return Optional.of(Long.parseLong(node.asText().trim()));
            } catch (NumberFormatException e) {
                // 落到下面统一报错
            }
        }
        throw new IllegalArgumentException("参数 " + name + " 应为整数");
    }

    @Override
    public boolean bool(String name, boolean defaultValue) {
        JsonNode node = root.get(name);
        if (node == null || node.isNull()) {
            return defaultValue;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isTextual() && (node.asText().equalsIgnoreCase("true") || node.asText().equalsIgnoreCase("false"))) {
            return Boolean.parseBoolean(node.asText());
        }
        throw new IllegalArgumentException("参数 " + name + " 应为 true 或 false");
    }
}
