package com.pubbge.liharness.tool;

import java.util.Objects;

/** 工具的执行结果，原样作为工具消息交给模型。失败时 output 应当说明原因，让模型能够自行纠正。 */
public record ToolResult(String output, boolean error) {

    public ToolResult {
        Objects.requireNonNull(output, "output");
    }

    public static ToolResult ok(String output) {
        return new ToolResult(output, false);
    }

    public static ToolResult error(String message) {
        return new ToolResult(message, true);
    }
}
