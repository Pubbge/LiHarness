package com.pubbge.liharness.plugins.camera;

import com.pubbge.liharness.plugins.camera.detect.Detector;
import com.pubbge.liharness.plugins.camera.detect.Diagnoser;
import com.pubbge.liharness.plugins.camera.detect.Diagnosis;
import com.pubbge.liharness.plugins.camera.model.CameraLog;
import com.pubbge.liharness.plugins.camera.parse.CameraLogLoader;
import com.pubbge.liharness.plugins.camera.parse.LogFileFilter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * 分析结果的缓存。一次分析 = 一组日志 + 解析出的领域模型 + 诊断结果，用一个短 id 引用，工具之间靠这个 id 共享，
 * 不必每次重新解析几百 MB 的日志。只保留最近几次，旧的连同解压目录一起删掉。线程安全。
 */
public final class CameraAnalyses {

    /** 内存里最多保留的分析数 */
    static final int MAX_CACHED = 8;

    /**
     * @param inputs    用户给的日志（文件、目录、压缩包）
     * @param directory 本次分析的工作目录：解压出来的文件、报告都放在这里
     */
    public record Analysis(String id, List<Path> inputs, CameraLog log, Diagnosis diagnosis, Path directory) {
    }

    private final Path root;
    private final Supplier<List<? extends Detector>> detectors;
    private final LogFileFilter filter;
    private final Map<String, Analysis> cache = new LinkedHashMap<>();

    CameraAnalyses(Path root, Supplier<List<? extends Detector>> detectors, LogFileFilter filter) {
        this.root = root;
        this.detectors = detectors;
        this.filter = filter;
    }

    /** 解析并诊断一组日志。 */
    public Analysis analyze(List<Path> inputs) throws IOException {
        String id = UUID.randomUUID().toString().substring(0, 8);
        Path directory = Files.createDirectories(root.resolve(id));
        CameraLog log = CameraLogLoader.load(inputs, directory, filter);
        Diagnosis diagnosis = Diagnoser.diagnose(log, detectors.get());
        Analysis analysis = new Analysis(id, List.copyOf(inputs), log, diagnosis, directory);
        synchronized (cache) {
            cache.put(id, analysis);
            while (cache.size() > MAX_CACHED) {
                String oldest = cache.keySet().iterator().next();
                Analysis evicted = cache.remove(oldest);
                delete(evicted.directory());
            }
        }
        return analysis;
    }

    public Optional<Analysis> find(String id) {
        synchronized (cache) {
            return Optional.ofNullable(cache.get(id == null ? "" : id.strip()));
        }
    }

    /** 插件停用时清空缓存。工作目录留着，下次启动时清理。 */
    void clear() {
        synchronized (cache) {
            cache.clear();
        }
    }

    /** 删掉上次运行留下的工作目录。 */
    void cleanStale() {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> dirs = Files.list(root)) {
            dirs.forEach(CameraAnalyses::delete);
        } catch (IOException ignored) {
            // 清理失败不影响使用
        }
    }

    private static void delete(Path directory) {
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ignored) {
            // 清理失败不影响使用
        }
    }
}
