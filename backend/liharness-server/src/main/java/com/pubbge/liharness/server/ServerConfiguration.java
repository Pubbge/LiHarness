package com.pubbge.liharness.server;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
}
