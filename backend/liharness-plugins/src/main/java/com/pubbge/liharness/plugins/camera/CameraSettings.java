package com.pubbge.liharness.plugins.camera;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.plugins.camera.model.LogKind;
import com.pubbge.liharness.plugins.camera.parse.LogFileFilter;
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
 * </pre>
 */
record CameraSettings(Map<String, List<String>> logFiles) {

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
