package com.pubbge.liharness.plugins.camera.parse;

import com.pubbge.liharness.plugins.camera.model.LogRef;
import com.pubbge.liharness.plugins.camera.model.Tombstone;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从文本中识别 native crash 的 tombstone 段：tombstone 文件、bugreport 里的 tombstone、logcat 里 DEBUG 标签打印的 crash。
 * 逐行喂入，遇到下一段开头或文件结束时把当前段落收尾。
 */
final class TombstoneParser {

    private static final Pattern HEADER = Pattern.compile("pid: (\\d+), tid: (\\d+), name: (.*?)\\s+>>> (.*?) <<<");
    private static final Pattern SIGNAL = Pattern.compile("signal (\\d+) \\((\\w+)\\)");
    private static final Pattern ABORT = Pattern.compile("Abort message: '(.*)'");
    private static final Pattern FRAME = Pattern.compile("#(\\d{2,3}) pc ([0-9a-fA-F]+)\\s+(.*)$");
    /** 每段最多保留的栈帧数 */
    private static final int MAX_FRAMES = 32;

    private final List<Tombstone> done = new ArrayList<>();
    private LogRef start;
    private String process;
    private String signal;
    private String abort;
    private List<String> frames;
    private List<LogRef> keyLines = new ArrayList<>();
    private boolean inBacktrace;
    /** 作为证据保留的栈帧行数 */
    private static final int KEY_FRAMES = 4;

    /** 正在读一段 crash。 */
    boolean active() {
        return start != null;
    }

    /** 喂入一行。text 是去掉 logcat 前缀后的内容（tombstone 文件则是原行）。 */
    void accept(String text, LogRef ref) {
        if (text.contains("*** *** ***")) {
            finish();
            start = ref;
            frames = new ArrayList<>();
            return;
        }
        Matcher header = HEADER.matcher(text);
        if (header.find()) {
            if (start == null || process != null) {
                finish();
                start = ref;
                frames = new ArrayList<>();
            }
            process = header.group(4).strip();
            keyLines.add(ref);
            return;
        }
        if (start == null) {
            return;
        }
        Matcher sig = SIGNAL.matcher(text);
        if (signal == null && sig.find()) {
            signal = sig.group(2);
            keyLines.add(ref);
            return;
        }
        Matcher ab = ABORT.matcher(text);
        if (ab.find()) {
            abort = ab.group(1);
            keyLines.add(ref);
            return;
        }
        if (text.contains("backtrace:")) {
            inBacktrace = true;
            return;
        }
        Matcher frame = FRAME.matcher(text);
        if (frame.find()) {
            if (frames.size() < MAX_FRAMES) {
                frames.add("#" + frame.group(1) + " " + frame.group(3).strip());
            }
            if (frames.size() <= KEY_FRAMES) {
                keyLines.add(ref);
            }
            return;
        }
        if (inBacktrace && !frames.isEmpty() && !text.isBlank()) {
            // 栈结束后是寄存器、内存映射等，这一段到此为止
            finish();
        }
    }

    List<Tombstone> finish() {
        if (start != null && (process != null || !frames.isEmpty())) {
            done.add(new Tombstone(process, signal, abort, frames, start, keyLines));
        }
        start = null;
        process = null;
        signal = null;
        abort = null;
        frames = null;
        keyLines = new ArrayList<>();
        inBacktrace = false;
        return done;
    }
}
