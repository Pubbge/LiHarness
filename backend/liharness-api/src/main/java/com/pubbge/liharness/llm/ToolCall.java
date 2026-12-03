package com.pubbge.liharness.llm;

import java.util.Objects;

/**
 * 模型发起的一次工具调用。
 *
 * @param id        模型给出的调用 id，工具结果靠它与调用对应
 * @param name      工具名
 * @param arguments JSON 对象形式的参数，原样保留模型的输出，可能不合法
 */
public record ToolCall(String id, String name, String arguments) {

    public ToolCall {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        arguments = arguments == null || arguments.isBlank() ? "{}" : arguments;
    }
}
