package com.pubbge.liharness.tool;

import com.pubbge.liharness.llm.ToolCall;

/** 沿拦截器链传递的一次工具调用。 */
public record ToolInvocation(Tool tool, ToolCall call, ToolArguments arguments, ToolContext context) {
}
