package com.pubbge.liharness.llm;

/**
 * 服务商下的一个模型。
 *
 * @param name            发给服务端的模型名
 * @param displayName     界面上显示的名字
 * @param contextWindow   上下文窗口（token）
 * @param maxOutputTokens 单次调用的输出上限（token）
 */
public record ModelInfo(String name, String displayName, int contextWindow, int maxOutputTokens) {
}
