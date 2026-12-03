package com.pubbge.liharness.plugins.calculator;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;

/** 计算一个四则运算表达式。 */
final class CalculatorTool implements Tool {

    @Override
    public String name() {
        return "calculator";
    }

    @Override
    public String description() {
        return "计算一个四则运算表达式，支持 + - * / 和括号，例如 (12+8)*3。需要精确计算时使用，不要心算。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"expression":{"type":"string","description":"四则运算表达式"}},"required":["expression"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        String expression = arguments.string("expression");
        return ToolResult.ok(expression + " = " + Arithmetic.format(Arithmetic.evaluate(expression)));
    }
}
