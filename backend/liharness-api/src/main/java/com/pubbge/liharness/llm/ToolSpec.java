package com.pubbge.liharness.llm;

import java.util.Objects;

/**
 * 发给模型的工具说明。
 *
 * @param parameters 参数的 JSON Schema
 */
public record ToolSpec(String name, String description, String parameters) {

    public ToolSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(parameters, "parameters");
    }
}
