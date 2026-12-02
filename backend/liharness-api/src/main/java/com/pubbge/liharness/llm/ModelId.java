package com.pubbge.liharness.llm;

import java.util.Objects;

/** 模型的全局标识，文本形式为 {@code 服务商/模型}，例如 {@code deepseek/deepseek-v4}。 */
public record ModelId(String provider, String model) {

    public ModelId {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(model, "model");
    }

    /**
     * @throws IllegalArgumentException 不是 {@code 服务商/模型} 的形式
     */
    public static ModelId parse(String text) {
        int slash = text == null ? -1 : text.indexOf('/');
        if (slash <= 0 || slash == text.length() - 1) {
            throw new IllegalArgumentException("模型标识应为 服务商/模型：" + text);
        }
        return new ModelId(text.substring(0, slash), text.substring(slash + 1));
    }

    @Override
    public String toString() {
        return provider + "/" + model;
    }
}
