package com.pubbge.liharness.runtime.kernel;

/** 插件状态变化时发布到事件总线。 */
public record PluginStateChanged(PluginStatus status) {
}
