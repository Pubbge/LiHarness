package com.pubbge.liharness.session;

/**
 * 一次模型调用的上下文构成，按来源拆账。token 数为估算值，用于观察各部分的占比。
 *
 * @param systemPrompt 系统提示词，包括技能注入
 * @param tools        工具定义
 */
public record ContextUsage(Part systemPrompt, Part tools, Part user, Part assistant, Part toolResults) {

    public long totalTokens() {
        return systemPrompt.tokens() + tools.tokens() + user.tokens() + assistant.tokens() + toolResults.tokens();
    }

    /** 一类内容的条数与 token 数。 */
    public record Part(int count, long tokens) {

        public static final Part EMPTY = new Part(0, 0);
    }
}
