package com.pubbge.liharness.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** 后端进程入口。由桌面外壳以 standalone profile 启动，开发时可用 dev profile 直接运行。 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class LiHarnessServer {

    public static void main(String[] args) {
        SpringApplication.run(LiHarnessServer.class, args);
    }
}
