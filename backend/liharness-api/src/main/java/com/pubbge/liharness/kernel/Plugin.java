package com.pubbge.liharness.kernel;

import java.util.Set;

/**
 * 可插拔的能力单元。通过 {@link PluginContext} 完成的一切注册，都会在插件停用时按注册的逆序自动撤销。
 *
 * <p>实现必须有无参构造器，内核据此实例化外部插件。
 */
public interface Plugin {

    /** 全局唯一，同时也是 settings.yaml 中 {@code plugins} 下的配置键。 */
    String id();

    /** 给界面展示的一句话说明。 */
    default String description() {
        return "";
    }

    /**
     * 依赖的服务类型。全部可用时才会调用 {@link #apply}；运行中任一服务消失，本插件自动停用，
     * 服务恢复后重新应用。
     */
    default Set<Class<?>> requires() {
        return Set.of();
    }

    /**
     * 注册本插件的能力。抛出异常时，已完成的注册全部回滚，插件进入失败状态，其他插件不受影响。
     */
    void apply(PluginContext context) throws Exception;
}
