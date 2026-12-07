package com.pubbge.liharness.plugins.camera.model;

/** 按文件名判断的日志种类。只用于挑选文件和展示，解析时每一行仍按内容识别格式。 */
public enum LogKind {
    /** camera 专用日志，例如 cam_ 开头的文件 */
    CAMERA("camera log"),
    /** main log（logcat main 缓冲区），例如 main_ 开头的文件 */
    MAIN("main log"),
    /** 内核日志：kernel、kmsg、dmesg */
    KERNEL("kernel log"),
    /** tombstone */
    CRASH("tombstone"),
    /** bugreport 文本 */
    BUGREPORT("bugreport"),
    /** 文件名不在规则里 */
    OTHER("其他");

    private final String label;

    LogKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
