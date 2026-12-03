package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Registration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 单例服务表。同一类型可以有多个提供者，按栈的方式管理：最后提供的生效，撤销后回退到前一个。
 *
 * <p>线程安全。某个类型从无到有、从有到无时发布 {@link ServiceChanged}，插件宿主据此启停依赖它的插件。
 * 事件在释放锁之后发布，监听器可以安全地再次调用本类。
 */
public final class ServiceRegistry {

    private final EventBus events;
    private final Map<Class<?>, List<Object>> stacks = new HashMap<>();

    public ServiceRegistry(EventBus events) {
        this.events = events;
    }

    public <T> Registration provide(Class<T> type, T service) {
        T checked = type.cast(service);
        boolean appeared;
        synchronized (stacks) {
            List<Object> stack = stacks.computeIfAbsent(type, t -> new ArrayList<>());
            appeared = stack.isEmpty();
            stack.add(checked);
        }
        if (appeared) {
            events.publish(new ServiceChanged(type, true));
        }
        return () -> withdraw(type, checked);
    }

    public <T> Optional<T> find(Class<T> type) {
        synchronized (stacks) {
            List<Object> stack = stacks.get(type);
            return stack == null || stack.isEmpty() ? Optional.empty() : Optional.of(type.cast(stack.get(stack.size() - 1)));
        }
    }

    /** 某个类型当前有几个提供者。 */
    public int providerCount(Class<?> type) {
        synchronized (stacks) {
            return stacks.getOrDefault(type, List.of()).size();
        }
    }

    public boolean hasAll(Collection<Class<?>> types) {
        synchronized (stacks) {
            return types.stream().allMatch(t -> !stacks.getOrDefault(t, List.of()).isEmpty());
        }
    }

    private void withdraw(Class<?> type, Object service) {
        boolean disappeared;
        synchronized (stacks) {
            List<Object> stack = stacks.get(type);
            if (stack == null || !stack.remove(service)) {
                return;
            }
            disappeared = stack.isEmpty();
        }
        if (disappeared) {
            events.publish(new ServiceChanged(type, false));
        }
    }

    /** 某个类型的服务出现或消失。 */
    public record ServiceChanged(Class<?> type, boolean available) {
    }
}
