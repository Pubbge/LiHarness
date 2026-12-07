package com.pubbge.liharness.plugins.camera.model;

import java.util.Locale;

public enum Level {
    VERBOSE,
    DEBUG,
    INFO,
    WARN,
    ERROR,
    FATAL;

    /** logcat 的单字母级别：V D I W E F。 */
    public static Level ofLogcat(char c) {
        return switch (c) {
            case 'V' -> VERBOSE;
            case 'D' -> DEBUG;
            case 'I' -> INFO;
            case 'W' -> WARN;
            case 'E' -> ERROR;
            case 'F', 'A' -> FATAL;
            default -> INFO;
        };
    }

    /** 内核驱动日志的前缀：CAM_ERR、CAM_WARN、CAM_INFO、CAM_DBG。 */
    public static Level ofKernel(String tag) {
        return switch (tag.toUpperCase(Locale.ROOT)) {
            case "ERR" -> ERROR;
            case "WARN" -> WARN;
            case "DBG" -> DEBUG;
            default -> INFO;
        };
    }

    public boolean atLeast(Level other) {
        return compareTo(other) >= 0;
    }
}
