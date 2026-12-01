package com.pubbge.liharness.server.llm;

/** 一次或多次模型调用消耗的 token 数。 */
public record TokenUsage(long input, long output) {

    public static final TokenUsage ZERO = new TokenUsage(0, 0);

    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(input + other.input, output + other.output);
    }
}
