package com.pubbge.liharness.server;

import com.pubbge.liharness.plugins.BuiltinPlugins;
import com.pubbge.liharness.runtime.Harness;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 启动内核并安装内置插件。内核是普通 Java 对象，Spring 只负责创建它、在退出时关闭它。 */
@Configuration(proxyBeanMethods = false)
class HarnessConfiguration {

    @Bean(destroyMethod = "close")
    Harness harness(ServerProperties properties) {
        return Harness.builder()
            .home(properties.dataDir())
            .workspace(properties.workspace())
            .plugins(BuiltinPlugins.all())
            .start();
    }

    /** SSE 心跳与父进程检查共用的定时线程。 */
    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService scheduler() {
        return Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "liharness-scheduler");
            thread.setDaemon(true);
            return thread;
        });
    }
}
