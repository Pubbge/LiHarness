package com.pubbge.liharness.plugins.openai;

import com.pubbge.liharness.kernel.Registration;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 检测长时间没有数据的连接。每个被监视的流登记一个截止时间，每次读到数据就往后推；
 * 后台线程每秒检查一次，超时的执行登记的动作（通常是关闭连接）。所有流共用一个后台线程。
 */
final class IdleWatch implements AutoCloseable {

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "liharness-openai-idle");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<Watched, Boolean> watched = new ConcurrentHashMap<>();

    IdleWatch() {
        scheduler.scheduleWithFixedDelay(this::check, 1, 1, TimeUnit.SECONDS);
    }

    Registration watch(Duration timeout, Runnable onIdle) {
        Watched entry = new Watched(timeout.toNanos(), onIdle);
        watched.put(entry, Boolean.TRUE);
        return entry.registration(watched);
    }

    /** 收到数据，推迟截止时间。 */
    static void touch(Registration registration) {
        if (registration instanceof Watched.Handle handle) {
            handle.owner().deadline = System.nanoTime() + handle.owner().timeoutNanos;
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        watched.clear();
    }

    private void check() {
        long now = System.nanoTime();
        for (Watched entry : watched.keySet()) {
            if (now - entry.deadline > 0 && watched.remove(entry) != null) {
                entry.onIdle.run();
            }
        }
    }

    private static final class Watched {

        final long timeoutNanos;
        final Runnable onIdle;
        volatile long deadline;

        Watched(long timeoutNanos, Runnable onIdle) {
            this.timeoutNanos = timeoutNanos;
            this.onIdle = onIdle;
            this.deadline = System.nanoTime() + timeoutNanos;
        }

        Registration registration(Map<Watched, Boolean> registry) {
            return new Handle(this, registry);
        }

        record Handle(Watched owner, Map<Watched, Boolean> registry) implements Registration {

            @Override
            public void close() {
                registry.remove(owner);
            }
        }
    }
}
