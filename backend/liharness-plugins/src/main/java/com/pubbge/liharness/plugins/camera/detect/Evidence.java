package com.pubbge.liharness.plugins.camera.detect;

import com.pubbge.liharness.plugins.camera.model.CamEvent;
import com.pubbge.liharness.plugins.camera.model.LogRef;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/** 检测器共用的小工具：挑证据行、比较十六进制值。 */
final class Evidence {

    private Evidence() {
    }

    /** 每组事件取前 n 条作为证据，按出现顺序合并去重。 */
    @SafeVarargs
    static List<LogRef> refs(int n, List<CamEvent>... groups) {
        Set<LogRef> refs = new LinkedHashSet<>();
        for (List<CamEvent> group : groups) {
            group.stream().limit(n).forEach(e -> refs.add(e.ref()));
        }
        return new ArrayList<>(refs);
    }

    @SafeVarargs
    static List<CamEvent> concat(List<CamEvent>... groups) {
        return Stream.of(groups).flatMap(List::stream).sorted((a, b) -> Long.compare(a.seq(), b.seq())).toList();
    }

    /** “0x0577”“577”“0X577” 都当作同一个值；解析不了时返回 -1。 */
    static long hex(String value) {
        if (value == null || value.isBlank()) {
            return -1;
        }
        String v = value.strip().toLowerCase(Locale.ROOT);
        if (v.startsWith("0x")) {
            v = v.substring(2);
        }
        try {
            return Long.parseLong(v, 16);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    static String hexText(long value) {
        return "0x" + Long.toHexString(value);
    }

    /** 多次出现时稍微提高置信度：一次可能是偶发，反复出现基本可以确定。 */
    static double repeated(double base, int count) {
        return count >= 3 ? Math.min(0.95, base + 0.05) : base;
    }
}
