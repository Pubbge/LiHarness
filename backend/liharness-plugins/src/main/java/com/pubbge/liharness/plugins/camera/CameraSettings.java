package com.pubbge.liharness.plugins.camera;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.plugins.camera.model.LogKind;
import com.pubbge.liharness.plugins.camera.parse.LogFileFilter;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * camera 插件的配置，对应 settings.yaml 中的 {@code plugins.camera}。
 *
 * <pre>
 * plugins:
 *   camera:
 *     logFiles:              # 按文件名挑日志的规则，只写要改的种类，其余用默认值
 *       camera: [cam_*]      # camera log
 *       main: [main_*]       # main log
 *       kernel: [kernel_*, dmesg*]
 *       crash: [tombstone*]
 *       bugreport: [bugreport*]
 *     caseDirectory: ~/camera-cases   # 案例库目录，建议是一个部门共用的 git 仓库；默认在插件数据目录下
 *     sourceDirectories:             # 源码目录：分析时检索代码、用代码佐证结论
 *       - ~/qcom/vendor/qcom/proprietary/camx
 *       - ~/qcom/vendor/qcom/proprietary/chi-cdk
 *       - ~/qcom/kernel/camera-kernel
 * </pre>
 */
record CameraSettings(Map<String, List<String>> logFiles, String caseDirectory, List<String> sourceDirectories) {

    /** 源码目录：分析员在这里检索代码、引用代码证据。~ 展开为主目录。 */
    List<Path> sourceRoots() {
        if (sourceDirectories == null) {
            return List.of();
        }
        return sourceDirectories.stream().filter(d -> d != null && !d.isBlank()).map(String::strip)
            .map(d -> Path.of(d.equals("~") || d.startsWith("~/") ? System.getProperty("user.home") + d.substring(1) : d))
            .toList();
    }

    /** 案例库目录；没配置时用插件数据目录下的 cases。~ 展开为主目录。 */
    Path caseDirectory(Path dataDirectory) {
        if (caseDirectory == null || caseDirectory.isBlank()) {
            return dataDirectory.resolve("cases");
        }
        String dir = caseDirectory.strip();
        return Path.of(dir.equals("~") || dir.startsWith("~/") ? System.getProperty("user.home") + dir.substring(1) : dir);
    }

    LogFileFilter filter() {
        Map<LogKind, List<String>> rules = new EnumMap<>(LogFileFilter.DEFAULTS);
        if (logFiles != null) {
            logFiles.forEach((kind, globs) -> {
                try {
                    rules.put(LogKind.valueOf(kind.strip().toUpperCase(Locale.ROOT)), globs == null ? List.of() : globs);
                } catch (IllegalArgumentException e) {
                    throw new ConfigurationException("plugins.camera.logFiles 里的种类只能是 camera、main、kernel、crash、bugreport：" + kind);
                }
            });
        }
        return new LogFileFilter(rules);
    }
}
