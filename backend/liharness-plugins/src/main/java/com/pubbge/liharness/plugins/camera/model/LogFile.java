package com.pubbge.liharness.plugins.camera.model;

import java.nio.file.Path;

/**
 * 参与分析的一个日志文件。
 *
 * @param name  显示名，也是 {@link LogRef#file()}：普通文件是文件名，压缩包里的是“压缩包名/条目路径”
 * @param path  磁盘上的位置（压缩包里的条目会先解压到分析目录）
 * @param lines 总行数
 * @param bytes 字节数
 * @param kind  按文件名判断的日志种类
 */
public record LogFile(String name, Path path, int lines, long bytes, LogKind kind) {
}
