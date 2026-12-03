package com.pubbge.liharness.kernel;

import java.util.Objects;

/**
 * 一种可以有多个实现同时生效的扩展，例如工具、模型服务商、Agent。
 *
 * <p>扩展点按实例比较，同名的两个扩展点互不相干。内核定义的扩展点集中在 {@link ExtensionPoints}。
 *
 * @param <T> 扩展的类型
 */
public final class ExtensionPoint<T extends Extension> {

    private final String name;
    private final Class<T> type;

    private ExtensionPoint(String name, Class<T> type) {
        this.name = Objects.requireNonNull(name, "name");
        this.type = Objects.requireNonNull(type, "type");
    }

    public static <T extends Extension> ExtensionPoint<T> of(String name, Class<T> type) {
        return new ExtensionPoint<>(name, type);
    }

    public String name() {
        return name;
    }

    public Class<T> type() {
        return type;
    }

    @Override
    public String toString() {
        return "ExtensionPoint[" + name + "]";
    }
}
