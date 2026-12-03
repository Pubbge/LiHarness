package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Extension;
import com.pubbge.liharness.kernel.ExtensionPoint;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Registration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** 所有扩展点的注册表。线程安全；读取走快照，不会因并发注册而失败。 */
public final class ExtensionRegistry {

    private final Map<ExtensionPoint<?>, CopyOnWriteArrayList<Extension>> points = new ConcurrentHashMap<>();

    /**
     * @throws IllegalStateException 扩展点内已有同名扩展
     */
    public <T extends Extension> Registration register(ExtensionPoint<T> point, T extension) {
        T checked = point.type().cast(extension);
        CopyOnWriteArrayList<Extension> list = slot(point);
        synchronized (list) {
            for (Extension existing : list) {
                if (existing.name().equals(checked.name())) {
                    throw new IllegalStateException(point.name() + " 中已有名为 " + checked.name() + " 的扩展");
                }
            }
            list.add(checked);
        }
        return () -> list.remove(checked);
    }

    public <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point) {
        return new LiveExtensions<>(point.type(), slot(point));
    }

    private CopyOnWriteArrayList<Extension> slot(ExtensionPoint<?> point) {
        return points.computeIfAbsent(point, p -> new CopyOnWriteArrayList<>());
    }

    private record LiveExtensions<T extends Extension>(Class<T> type, List<Extension> source) implements Extensions<T> {

        @Override
        public List<T> all() {
            return source.stream().map(type::cast).toList();
        }

        @Override
        public Optional<T> find(String name) {
            return source.stream().filter(e -> e.name().equals(name)).map(type::cast).findFirst();
        }
    }
}
