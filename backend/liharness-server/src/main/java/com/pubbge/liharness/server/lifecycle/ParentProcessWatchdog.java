package com.pubbge.liharness.server.lifecycle;

import com.pubbge.liharness.server.ServerProperties;
import java.lang.System.Logger.Level;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 桌面外壳异常退出（例如被强制结束）时来不及请求关闭接口。看门狗每两秒检查一次父进程，
 * 发现它不在了就关闭本进程，避免留下孤儿进程。没有设置 parentPid 时不做任何事。
 */
@Component
class ParentProcessWatchdog implements SmartLifecycle {

    private static final System.Logger LOG = System.getLogger(ParentProcessWatchdog.class.getName());

    private final ServerProperties properties;
    private final ConfigurableApplicationContext application;
    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> check;

    ParentProcessWatchdog(ServerProperties properties, ConfigurableApplicationContext application,
            ScheduledExecutorService scheduler) {
        this.properties = properties;
        this.application = application;
        this.scheduler = scheduler;
    }

    @Override
    public synchronized void start() {
        Long pid = properties.parentPid();
        if (pid == null || check != null) {
            return;
        }
        check = scheduler.scheduleWithFixedDelay(() -> {
            boolean alive = ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
            if (!alive) {
                LOG.log(Level.INFO, "父进程 " + pid + " 已退出，后端随之关闭");
                new Thread(application::close, "liharness-parent-exit").start();
            }
        }, 2, 2, TimeUnit.SECONDS);
    }

    @Override
    public synchronized void stop() {
        if (check != null) {
            check.cancel(false);
            check = null;
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return check != null;
    }
}
