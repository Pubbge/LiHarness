package com.pubbge.liharness.plugins.camera.parse;

import com.pubbge.liharness.plugins.camera.model.Layer;
import com.pubbge.liharness.plugins.camera.model.Level;
import com.pubbge.liharness.plugins.camera.model.TimeBase;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 识别一行日志的格式，拆出时间、级别、组件、函数和消息。支持：
 * <ul>
 *   <li>logcat threadtime：{@code 04-23 15:26:17.232 16137 16137 W CamX    : [ WARN][CSL    ] 文件:行 函数() 消息}</li>
 *   <li>Android Studio 导出的 logcat：{@code 2024-02-23 23:04:30.754 21733-21739 CamX  进程  E  消息}</li>
 *   <li>内核日志（dmesg、journalctl、bugreport 的 KERNEL LOG 段）：一行里任何位置出现
 *       {@code CAM_ERR: CAM-ISP: 函数: 行号 消息}，时间取 {@code [ 1420.000213]}</li>
 * </ul>
 * 不是 camera 相关的行返回 null，不进入领域模型。
 */
final class LineParser {

    /** 解析结果。lineNumber 是源码行号（CamX 的“文件:行”或内核的行号），没有时为空。 */
    record Parsed(TimeBase timeBase, double time, Layer layer, Level level, String component, String function,
            String sourceLine, String message, int pid, String tag) {
    }

    private static final Pattern THREADTIME = Pattern.compile(
        "(?:^|\\s)(\\d{2})-(\\d{2})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\.(\\d{3,6})\\s+(?:\\S+\\s+)?(\\d+)\\s+(\\d+)\\s+([VDIWEFA])\\s+(.+?)\\s*:\\s?(.*)$");
    private static final Pattern STUDIO = Pattern.compile(
        "^(\\d{4})-(\\d{2})-(\\d{2})\\s+(\\d{2}):(\\d{2}):(\\d{2})\\.(\\d{3})\\s+(\\d+)-(\\d+)\\s+(\\S+)\\s+(\\S+)\\s+([VDIWEFA])\\s+(.*)$");
    private static final Pattern KERNEL = Pattern.compile(
        "CAM_(ERR|WARN|INFO|DBG)\\w*:\\s*(CAM[X]?-[A-Z0-9_-]+):\\s*(\\w+):?\\s*(\\d+)?:?\\s*(.*)$");
    private static final Pattern KERNEL_TIME = Pattern.compile("\\[\\s*(\\d+\\.\\d+)\\]");
    /** 没有 CAM_ 前缀、但明显属于 camera 的内核行，例如 arm-smmu 报告 camera 上下文的 fault */
    private static final Pattern KERNEL_CAMERA_FAULT = Pattern.compile("(?i)(context fault|page fault).*(cam|ife|ipe|bps|icp)");
    private static final Pattern CAMX_BODY = Pattern.compile(
        "^\\[\\s*(\\w+)\\s*]\\[\\s*(\\w+)\\s*]\\s*(\\S+?)\\s*:\\s*(\\d+)\\s+(\\w+)\\(\\)\\s*(.*)$");
    private static final Pattern CHI_BODY = Pattern.compile(
        "^\\[\\s*(\\w+)\\s*]\\s*(\\S+?)\\s*:\\s*(\\d+)\\s+(\\w+)\\(\\)\\s*(.*)$");
    /** 相机框架的 logcat 标签 */
    private static final Pattern FRAMEWORK_TAG = Pattern.compile(
        "(?i)^(Camera3-.*|Camera2.*|CameraService.*|CameraDevice.*|CameraProvider.*|CameraCaptureSession|CameraManager.*"
            + "|cameraserver|ImageReader.*|Legacy-CameraDevice-JNI|RequestThread.*)$");
    /** 显示与 buffer 队列的 logcat 标签 */
    private static final Pattern DISPLAY_TAG = Pattern.compile(
        "^(SurfaceFlinger|BufferQueue.*|BLASTBufferQueue|Surface|SurfaceView|SurfaceControl|HWComposer|Choreographer)$");
    private static final Pattern CRASH_TAG = Pattern.compile("^(libc|DEBUG|crash_dump(32|64)?|tombstoned)$");

    private LineParser() {
    }

    /** 这一行是不是 logcat 格式（不管是不是 camera 相关）。 */
    static boolean isLogcat(String line) {
        return THREADTIME.matcher(line).find() || STUDIO.matcher(line).find();
    }

    static Parsed parse(String line) {
        if (line.contains("CAM_")) {
            Parsed kernel = kernel(line);
            if (kernel != null) {
                return kernel;
            }
        }
        Matcher m = THREADTIME.matcher(line);
        if (m.find()) {
            double time = wallSeconds(m.group(1), m.group(2), m.group(3), m.group(4), m.group(5), m.group(6));
            return logcat(time, Integer.parseInt(m.group(7)), m.group(9).charAt(0), m.group(10).strip(), m.group(11));
        }
        m = STUDIO.matcher(line);
        if (m.find()) {
            double time = wallSeconds(m.group(2), m.group(3), m.group(4), m.group(5), m.group(6), m.group(7));
            return logcat(time, Integer.parseInt(m.group(8)), m.group(12).charAt(0), m.group(10).strip(), m.group(13));
        }
        if (KERNEL_CAMERA_FAULT.matcher(line).find()) {
            Matcher t = KERNEL_TIME.matcher(line);
            boolean timed = t.find();
            return new Parsed(timed ? TimeBase.BOOT : TimeBase.NONE, timed ? Double.parseDouble(t.group(1)) : 0,
                Layer.KERNEL, Level.ERROR, "SMMU", "", "", line.strip(), 0, "");
        }
        return null;
    }

    private static Parsed kernel(String line) {
        Matcher m = KERNEL.matcher(line);
        if (!m.find()) {
            return null;
        }
        Matcher t = KERNEL_TIME.matcher(line);
        boolean timed = t.find() && t.start() < m.start();
        return new Parsed(timed ? TimeBase.BOOT : TimeBase.NONE, timed ? Double.parseDouble(t.group(1)) : 0,
            Layer.KERNEL, Level.ofKernel(m.group(1)), m.group(2), m.group(3), m.group(4) == null ? "" : m.group(4),
            m.group(5).strip(), 0, "");
    }

    private static Parsed logcat(double time, int pid, char levelChar, String tag, String body) {
        Level level = Level.ofLogcat(levelChar);
        if (tag.equals("CamX")) {
            Matcher m = CAMX_BODY.matcher(body);
            if (m.find()) {
                return new Parsed(TimeBase.WALL, time, Layer.CAMX, camxLevel(m.group(1), level), m.group(2),
                    m.group(5), m.group(3) + ":" + m.group(4), m.group(6).strip(), pid, tag);
            }
            return new Parsed(TimeBase.WALL, time, Layer.CAMX, level, "", "", "", body.strip(), pid, tag);
        }
        if (tag.startsWith("CHI")) {
            Matcher m = CHI_BODY.matcher(body);
            if (m.find()) {
                return new Parsed(TimeBase.WALL, time, Layer.CHI, camxLevel(m.group(1), level), tag, m.group(4),
                    m.group(2) + ":" + m.group(3), m.group(5).strip(), pid, tag);
            }
            return new Parsed(TimeBase.WALL, time, Layer.CHI, level, tag, "", "", body.strip(), pid, tag);
        }
        if (FRAMEWORK_TAG.matcher(tag).matches()) {
            return new Parsed(TimeBase.WALL, time, Layer.FRAMEWORK, level, tag, "", "", body.strip(), pid, tag);
        }
        if (DISPLAY_TAG.matcher(tag).matches()) {
            return new Parsed(TimeBase.WALL, time, Layer.DISPLAY, level, tag, "", "", body.strip(), pid, tag);
        }
        if (CRASH_TAG.matcher(tag).matches()) {
            return new Parsed(TimeBase.WALL, time, Layer.CRASH, level, tag, "", "", body, pid, tag);
        }
        // 相机应用的标签各家不同（SnapCam、OppoCamera、CameraApp……），含 cam 的都收进来
        if (tag.toLowerCase(Locale.ROOT).contains("cam")) {
            return new Parsed(TimeBase.WALL, time, Layer.OTHER, level, tag, "", "", body.strip(), pid, tag);
        }
        return null;
    }

    /** CamX 消息里自带的级别（ERROR、WARN、INFO、VERB……）比 logcat 的单字母更准。 */
    private static Level camxLevel(String word, Level fallback) {
        return switch (word.toUpperCase(Locale.ROOT)) {
            case "ERROR" -> Level.ERROR;
            case "WARN", "WARNING" -> Level.WARN;
            case "INFO", "CONFIG", "REQMAP", "PERF" -> Level.INFO;
            case "VERB", "VERBOSE", "ENTRY", "EXIT", "DEBUG" -> Level.VERBOSE;
            default -> fallback;
        };
    }

    /** 月-日 时:分:秒.小数 → 当年内的秒数。只用于同一份 logcat 内比较先后，不考虑跨年。 */
    private static double wallSeconds(String month, String day, String h, String min, String s, String fraction) {
        int dayOfYear = (Integer.parseInt(month) - 1) * 31 + Integer.parseInt(day);
        double frac = Double.parseDouble("0." + fraction);
        return dayOfYear * 86400.0 + Integer.parseInt(h) * 3600 + Integer.parseInt(min) * 60 + Integer.parseInt(s) + frac;
    }
}
