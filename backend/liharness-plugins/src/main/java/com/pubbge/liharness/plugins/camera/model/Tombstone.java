package com.pubbge.liharness.plugins.camera.model;

import java.util.List;
import java.util.Locale;

/**
 * 一次 native crash：来自 tombstone 文件、bugreport 里的 tombstone 段，或 logcat 里 DEBUG 标签打印的 crash 信息。
 *
 * @param process      进程名（tombstone 里 >>> ... <<< 之间的部分）
 * @param signal       例如 SIGSEGV、SIGABRT
 * @param abortMessage abort 消息，没有时为空
 * @param frames       回溯栈，每项是“#00 pc 地址 库 (函数)”这一行去掉前缀的内容
 * @param ref          crash 开头那一行
 * @param keyLines     关键行：进程、信号、abort 消息和前几帧栈，作为证据引用
 */
public record Tombstone(String process, String signal, String abortMessage, List<String> frames, LogRef ref,
        List<LogRef> keyLines) {

    public Tombstone {
        keyLines = List.copyOf(keyLines);
        process = process == null ? "" : process;
        signal = signal == null ? "" : signal;
        abortMessage = abortMessage == null ? "" : abortMessage;
        frames = List.copyOf(frames);
    }

    /** 进程或调用栈和 camera 有关：camera provider、cameraserver，或栈里有 camx / chi / camera 的库。 */
    public boolean cameraRelated() {
        String p = process.toLowerCase(Locale.ROOT);
        if (p.contains("camera") || p.contains("cameraserver")) {
            return true;
        }
        return frames.stream().anyMatch(Tombstone::isCameraFrame);
    }

    /** 第一帧 camera 相关的栈，作为 crash 位置；找不到时用第一帧。 */
    public String topCameraFrame() {
        return frames.stream().filter(Tombstone::isCameraFrame).findFirst()
            .orElse(frames.isEmpty() ? "" : frames.get(0));
    }

    static boolean isCameraFrame(String frame) {
        String f = frame.toLowerCase(Locale.ROOT);
        return f.contains("camx") || f.contains("chi") || f.contains("camera") || f.contains("libcam");
    }
}
