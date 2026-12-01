package com.pubbge.liharness.server.web;

import java.util.Map;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** 桌面外壳用来管理后端进程的接口：就绪检查与优雅关闭。 */
@RestController
class SystemController {

    private final ConfigurableApplicationContext application;

    SystemController(ConfigurableApplicationContext application) {
        this.application = application;
    }

    @GetMapping("/api/health")
    Map<String, String> health() {
        return Map.of("status", "UP");
    }

    /** 先返回 202，再在另一个线程里关闭，保证响应能送达。 */
    @PostMapping("/api/admin/shutdown")
    ResponseEntity<Void> shutdown() {
        Thread closer = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            application.close();
        }, "liharness-shutdown");
        closer.start();
        return ResponseEntity.accepted().build();
    }
}
