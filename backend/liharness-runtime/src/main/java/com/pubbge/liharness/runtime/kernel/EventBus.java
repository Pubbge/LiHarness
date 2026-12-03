package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Registration;
import java.lang.System.Logger.Level;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 进程内的同步事件总线。按事件的运行时类型分发，订阅父类型可以收到子类型的事件。
 *
 * <p>线程安全。监听器在发布者的线程上依次执行，单个监听器抛出的异常会被记录，不影响其他监听器和发布者。
 */
public final class EventBus {

    private static final System.Logger LOG = System.getLogger(EventBus.class.getName());

    private final CopyOnWriteArrayList<Subscription<?>> subscriptions = new CopyOnWriteArrayList<>();

    public void publish(Object event) {
        Objects.requireNonNull(event, "event");
        for (Subscription<?> subscription : subscriptions) {
            subscription.deliver(event);
        }
    }

    public <E> Registration subscribe(Class<E> eventType, Consumer<? super E> listener) {
        Subscription<E> subscription = new Subscription<>(eventType, listener);
        subscriptions.add(subscription);
        return () -> subscriptions.remove(subscription);
    }

    private record Subscription<E>(Class<E> type, Consumer<? super E> listener) {

        void deliver(Object event) {
            if (!type.isInstance(event)) {
                return;
            }
            try {
                listener.accept(type.cast(event));
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "事件监听器处理 " + event.getClass().getSimpleName() + " 时出错", e);
            }
        }
    }
}
