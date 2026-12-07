package com.pubbge.liharness.plugins.camera.model;

/**
 * 时间戳的基准。logcat 用墙上时间，dmesg 用开机后的秒数，两者没有共同的锚点，不能直接比较先后。
 */
public enum TimeBase {
    /** logcat：月-日 时:分:秒.毫秒，换算成当年内的秒数 */
    WALL,
    /** dmesg：开机后的秒数 */
    BOOT,
    /** 这一行没有时间戳 */
    NONE
}
