package com.pubbge.liharness.runtime.kernel;

/**
 * 插件当前的状态，供界面和诊断信息使用。
 *
 * @param error 处于 FAILED 时的失败原因，否则为 null
 */
public record PluginStatus(String id, String description, PluginState state, String error) {
}
