package com.pubbge.liharness.runtime.kernel;

/** 插件的生命周期状态。 */
public enum PluginState {
    /** 已安装并启用，等待 {@code requires()} 中的服务全部可用。 */
    WAITING,
    /** {@code apply} 已成功执行，注册全部生效。 */
    ACTIVE,
    /** {@code apply} 抛出异常，注册已回滚。 */
    FAILED,
    /** 被用户停用。 */
    DISABLED
}
