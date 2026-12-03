package com.pubbge.liharness.kernel;

import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * 插件与内核之间唯一的通道。每个插件拿到自己的一份，返回的 {@link Registration} 都已记入插件作用域。
 *
 * <p>只能在 {@link Plugin#apply} 执行期间及插件运行期间使用；插件停用后调用会抛出 {@link IllegalStateException}。
 */
public interface PluginContext {

    String pluginId();

    /**
     * 取一个在 {@link Plugin#requires()} 中声明过的服务。
     *
     * @throws IllegalArgumentException 没有声明这个依赖
     */
    <T> T service(Class<T> type);

    /**
     * 提供一个单例服务。同一类型已有服务时，新注册的生效；撤销后回退到之前的那个。
     */
    <T> Registration provide(Class<T> type, T service);

    /**
     * 向扩展点追加一项。
     *
     * @throws IllegalStateException 扩展点内已有同名扩展
     */
    <T extends Extension> Registration register(ExtensionPoint<T> point, T extension);

    /** 读取某个扩展点的实时视图，可以是其他插件注册的扩展。 */
    <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point);

    /** 订阅某一类事件。监听器在发布者的线程上执行，抛出的异常会被记录并隔离。 */
    <E> Registration on(Class<E> eventType, Consumer<? super E> listener);

    /** 登记插件停用时要执行的清理，例如关闭线程池、断开外部连接。 */
    void onDispose(Runnable cleanup);

    /** 本插件的配置，即 settings.yaml 中 {@code plugins.<id>} 这一节。 */
    PluginConfig config();

    /** 本插件专属的数据目录，首次调用时创建。 */
    Path dataDirectory();
}
