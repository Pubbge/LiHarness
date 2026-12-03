package com.pubbge.liharness.tool;

import java.util.Optional;

/**
 * 已解析的工具参数。取必填参数时缺失或类型不符会抛出 {@link IllegalArgumentException}，
 * 由工具管线转成错误结果交给模型。
 */
public interface ToolArguments {

    /** 模型给出的原始 JSON。 */
    String raw();

    String string(String name);

    Optional<String> optionalString(String name);

    long integer(String name);

    Optional<Long> optionalInteger(String name);

    boolean bool(String name, boolean defaultValue);
}
