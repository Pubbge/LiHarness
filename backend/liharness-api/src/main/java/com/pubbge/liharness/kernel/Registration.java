package com.pubbge.liharness.kernel;

/**
 * 一次注册的句柄，关闭即撤销这次注册。重复关闭无效果。
 *
 * <p>通过 {@link PluginContext} 得到的句柄已记入插件作用域，插件停用时会统一撤销，插件通常不需要自己关闭。
 */
@FunctionalInterface
public interface Registration extends AutoCloseable {

    @Override
    void close();
}
