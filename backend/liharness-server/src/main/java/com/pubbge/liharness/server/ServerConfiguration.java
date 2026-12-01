package com.pubbge.liharness.server;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 进程内共用的基础设施。 */
@Configuration(proxyBeanMethods = false)
class ServerConfiguration {

    /** 父进程检查等定时任务共用的线程。 */
    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService scheduler() {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "liharness-scheduler");
            thread.setDaemon(true);
            return thread;
        });
    }

    /** 执行模型调用的线程：守护线程，带编号便于在日志和线程转储中辨认。 */
    @Bean(destroyMethod = "shutdownNow")
    ExecutorService turnExecutor() {
        AtomicInteger counter = new AtomicInteger();
        return Executors.newCachedThreadPool(task -> {
            Thread thread = new Thread(task, "liharness-turn-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }
}
