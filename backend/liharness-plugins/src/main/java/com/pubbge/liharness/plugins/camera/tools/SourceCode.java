package com.pubbge.liharness.plugins.camera.tools;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 配置的源码目录（CamX、CHI-CDK、camera-kernel……），代码检索和代码证据核对都只在这些目录里进行。 */
public record SourceCode(List<Path> roots) {

    /** 检索的文件类型 */
    static final Set<String> EXTENSIONS = Set.of("c", "h", "cc", "cpp", "cxx", "hpp", "hh", "java", "kt", "xml", "dts",
        "dtsi", "mk", "bp", "py", "aidl", "hal", "json", "txt", "sh");
    /** 跳过的目录：版本库、构建产物、预编译 */
    static final Set<String> SKIPPED = Set.of(".git", ".repo", "out", "build", "node_modules", "prebuilts", "target", ".idea");
    /** 单个文件超过这个大小不检索 */
    static final long MAX_FILE = 2L * 1024 * 1024;

    public SourceCode {
        roots = List.copyOf(roots);
    }

    public boolean configured() {
        return !roots.isEmpty();
    }

    static boolean searchable(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        return dot > 0 && EXTENSIONS.contains(name.substring(dot + 1));
    }

    String describe() {
        return roots.isEmpty() ? "（没有配置源码目录）" : String.join("、", roots.stream().map(Path::toString).toList());
    }
}
