package com.pubbge.liharness.plugins.camera.parse;

import com.pubbge.liharness.plugins.camera.model.LogKind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 按文件名挑日志。日志目录、压缩包里通常还有 radio、events、system 等和 camera 无关的文件，
 * 只读名字匹配的那些，既快又少噪音。规则是文件名（不含目录、不区分大小写）的通配符，* 匹配任意字符，? 匹配一个字符。
 *
 * <p>默认规则：camera log 是 cam_ 开头，main log 是 main_ 开头，另外认 kernel/kmsg/dmesg、tombstone、bugreport。
 * 各项目的命名不同，可以在 settings.yaml 的 {@code plugins.camera.logFiles} 里改。
 */
public final class LogFileFilter {

    /** 默认规则，按种类列出。 */
    public static final Map<LogKind, List<String>> DEFAULTS = defaults();

    private final Map<LogKind, List<Pattern>> patterns = new EnumMap<>(LogKind.class);

    public LogFileFilter(Map<LogKind, List<String>> globs) {
        globs.forEach((kind, list) -> patterns.put(kind, list.stream().map(LogFileFilter::compile).toList()));
    }

    public static LogFileFilter defaultFilter() {
        return new LogFileFilter(DEFAULTS);
    }

    /** 文件名属于哪一种；都不匹配时是 OTHER。按 CAMERA、MAIN、KERNEL、CRASH、BUGREPORT 的顺序匹配。 */
    public LogKind classify(String path) {
        String name = baseName(path).toLowerCase(Locale.ROOT);
        for (Map.Entry<LogKind, List<Pattern>> entry : patterns.entrySet()) {
            if (entry.getValue().stream().anyMatch(p -> p.matcher(name).matches())) {
                return entry.getKey();
            }
        }
        return LogKind.OTHER;
    }

    /**
     * 排列顺序：先按种类，再按文件名的“自然顺序”，让 main_log.2 排在 main_log.10 前面。
     */
    static final Comparator<String> NATURAL = LogFileFilter::naturalCompare;

    static String baseName(String path) {
        String p = path.replace('\\', '/');
        String name = p.substring(p.lastIndexOf('/') + 1);
        return name.toLowerCase(Locale.ROOT).endsWith(".gz") ? name.substring(0, name.length() - 3) : name;
    }

    private static Pattern compile(String glob) {
        StringBuilder regex = new StringBuilder();
        for (char c : glob.strip().toLowerCase(Locale.ROOT).toCharArray()) {
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }

    private static Map<LogKind, List<String>> defaults() {
        Map<LogKind, List<String>> map = new EnumMap<>(LogKind.class);
        map.put(LogKind.CAMERA, List.of("cam_*", "camera_*"));
        map.put(LogKind.MAIN, List.of("main_*", "logcat*"));
        map.put(LogKind.KERNEL, List.of("kernel*", "kmsg*", "last_kmsg*", "dmesg*"));
        map.put(LogKind.CRASH, List.of("tombstone*"));
        map.put(LogKind.BUGREPORT, List.of("bugreport*"));
        return map;
    }

    private static final Pattern CHUNK = Pattern.compile("\\d+|\\D+");

    private static int naturalCompare(String a, String b) {
        List<String> x = chunks(a.toLowerCase(Locale.ROOT));
        List<String> y = chunks(b.toLowerCase(Locale.ROOT));
        for (int i = 0; i < Math.min(x.size(), y.size()); i++) {
            String p = x.get(i);
            String q = y.get(i);
            int c;
            if (Character.isDigit(p.charAt(0)) && Character.isDigit(q.charAt(0))) {
                c = new java.math.BigInteger(p).compareTo(new java.math.BigInteger(q));
            } else {
                c = p.compareTo(q);
            }
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(x.size(), y.size());
    }

    private static List<String> chunks(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = CHUNK.matcher(s);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }
}
