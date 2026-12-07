package com.pubbge.liharness.plugins.camera.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 一次分析的全部日志，已经转换成 camera 领域模型：识别出的事件和 crash。原始文本留在磁盘上，按需读取。
 * 创建后不再修改，可以被多个线程同时读。
 */
public final class CameraLog {

    private final List<LogFile> files;
    private final List<CamEvent> events;
    private final List<Tombstone> tombstones;
    private final Map<String, List<CamEvent>> bySignal;

    public CameraLog(List<LogFile> files, List<CamEvent> events, List<Tombstone> tombstones) {
        this.files = List.copyOf(files);
        this.events = events.stream().sorted(Comparator.comparingLong(CamEvent::seq)).toList();
        this.tombstones = List.copyOf(tombstones);
        Map<String, List<CamEvent>> index = new LinkedHashMap<>();
        for (CamEvent event : this.events) {
            if (event.signal() != null) {
                index.computeIfAbsent(event.signal(), k -> new ArrayList<>()).add(event);
            }
        }
        index.replaceAll((k, v) -> List.copyOf(v));
        this.bySignal = Map.copyOf(index);
    }

    public List<LogFile> files() {
        return files;
    }

    /** 全部 camera 相关事件，按文件和行号的顺序。 */
    public List<CamEvent> events() {
        return events;
    }

    public List<Tombstone> tombstones() {
        return tombstones;
    }

    public List<CamEvent> signal(String code) {
        return bySignal.getOrDefault(code, List.of());
    }

    public boolean has(String code) {
        return !signal(code).isEmpty();
    }

    public Optional<CamEvent> first(String code) {
        List<CamEvent> list = signal(code);
        return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
    }

    /** 各信号出现的次数。 */
    public Map<String, Integer> signalCounts() {
        return bySignal.entrySet().stream()
            .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().size(), (a, b) -> a, LinkedHashMap::new));
    }

    /** 各层的事件数。 */
    public Map<Layer, Integer> layerCounts() {
        Map<Layer, Integer> counts = new EnumMap<>(Layer.class);
        events.forEach(e -> counts.merge(e.layer(), 1, Integer::sum));
        return counts;
    }

    public Optional<LogFile> file(String name) {
        return files.stream().filter(f -> f.name().equals(name)).findFirst();
    }

    /** seq 之前（不含）同一时间基准下的事件，用于“这个错误之前发生了什么”。 */
    public List<CamEvent> before(CamEvent anchor, String signalCode) {
        return signal(signalCode).stream()
            .filter(e -> e.seq() < anchor.seq() || sameBaseEarlier(e, anchor))
            .toList();
    }

    private static boolean sameBaseEarlier(CamEvent e, CamEvent anchor) {
        return e.timeBase() != TimeBase.NONE && e.timeBase() == anchor.timeBase() && e.time() < anchor.time();
    }
}
