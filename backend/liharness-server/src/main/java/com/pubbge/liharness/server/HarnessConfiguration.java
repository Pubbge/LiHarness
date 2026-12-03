package com.pubbge.liharness.server;

import com.pubbge.liharness.plugins.BuiltinPlugins;
import com.pubbge.liharness.runtime.Harness;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 启动内核并安装内置插件。内核是普通 Java 对象，Spring 只负责创建它、在退出时关闭它。 */
@Configuration(proxyBeanMethods = false)
class HarnessConfiguration {

    @Bean(destroyMethod = "close")
    Harness harness(ServerProperties properties) {
        return Harness.builder()
            .home(properties.dataDir())
            .plugins(BuiltinPlugins.all())
            .start();
    }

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
