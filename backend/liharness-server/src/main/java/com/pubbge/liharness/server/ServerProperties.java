package com.pubbge.liharness.server;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 启动参数，前缀 {@code liharness}。由桌面外壳通过命令行或环境变量传入。
 *
 * @param dataDir   配置与数据目录，存放 settings.yaml、凭据和会话
 * @param workspace 工具可以访问的工作区
 * @param token     访问令牌；为空时拒绝全部 API 请求
 * @param parentPid 桌面外壳的进程号；设置后外壳退出时本进程随之退出
 */
@ConfigurationProperties("liharness")
public record ServerProperties(Path dataDir, Path workspace, String token, Long parentPid) {
}
