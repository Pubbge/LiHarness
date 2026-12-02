package com.pubbge.liharness.cancel;

import com.pubbge.liharness.kernel.Registration;
import java.util.ArrayList;
import java.util.List;

/**
 * 协作式取消令牌。发起方调用 {@link #cancel()}，执行方在阻塞点之前检查，或注册回调来中断阻塞操作。
 *
 * <p>线程安全。取消不可撤回；令牌已取消时注册的回调会在当前线程立即执行。
 */
public final class CancellationToken {

    /** 永远不会被取消的令牌，给不需要取消的调用使用。 */
    public static final CancellationToken NONE = new CancellationToken(false);

    private final boolean cancellable;
    private final List<Runnable> callbacks = new ArrayList<>();
    private boolean cancelled;

    public CancellationToken() {
        this(true);
    }

    private CancellationToken(boolean cancellable) {
        this.cancellable = cancellable;
    }

    /** 取消，并按注册顺序执行回调。重复调用无效果。 */
    public void cancel() {
        if (!cancellable) {
            throw new UnsupportedOperationException("NONE 令牌不能取消");
        }
        List<Runnable> toRun;
        synchronized (this) {
            if (cancelled) {
                return;
            }
            cancelled = true;
            toRun = List.copyOf(callbacks);
            callbacks.clear();
        }
        toRun.forEach(Runnable::run);
    }

    public synchronized boolean isCancelled() {
        return cancelled;
    }

    /** @throws CancelledException 令牌已取消 */
    public void throwIfCancelled() {
        if (isCancelled()) {
            throw new CancelledException();
        }
    }

    /** 注册取消回调，常用于关闭阻塞中的连接。回调应当快速返回且不抛异常。 */
    public Registration onCancel(Runnable callback) {
        synchronized (this) {
            if (!cancelled) {
                callbacks.add(callback);
                return () -> {
                    synchronized (this) {
                        callbacks.remove(callback);
                    }
                };
            }
        }
        callback.run();
        return () -> { };
    }

    /** 创建一个子令牌：本令牌取消时子令牌随之取消，子令牌单独取消不影响本令牌。 */
    public CancellationToken child() {
        CancellationToken child = new CancellationToken();
        if (cancellable) {
            onCancel(child::cancel);
        }
        return child;
    }
}
