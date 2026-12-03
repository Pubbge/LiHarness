package com.pubbge.liharness.plugins.filesystem;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** 把工具参数里的路径解析成工作区内的绝对路径，并提供遍历时要跳过的目录。 */
final class WorkspacePaths {

    /** 遍历时跳过的目录：版本库元数据、依赖和构建产物，搜索它们只会产生噪音。 */
    static final Set<String> SKIPPED_DIRECTORIES = Set.of(".git", "node_modules", "target", "build", "dist", ".idea", ".gradle");

    private WorkspacePaths() {
    }

    /**
     * 相对路径基于工作区；{@code ~} 展开为用户主目录。解析符号链接后仍须位于工作区内。
     *
     * @throws IllegalArgumentException 路径在工作区之外
     */
    static Path resolve(Path workspace, String path) {
        String expanded = path.strip();
        if (expanded.equals("~") || expanded.startsWith("~/")) {
            expanded = System.getProperty("user.home") + expanded.substring(1);
        }
        Path root = real(workspace.toAbsolutePath().normalize());
        Path target = root.resolve(expanded).normalize();
        Path existing = target;
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        Path checked = existing == null ? target : real(existing).resolve(existing.relativize(target)).normalize();
        if (!checked.startsWith(root)) {
            throw new IllegalArgumentException("路径 " + path + " 不在工作区 " + root + " 内");
        }
        return checked;
    }

    /** 相对工作区的显示路径。 */
    static String display(Path workspace, Path file) {
        Path root = real(workspace.toAbsolutePath().normalize());
        return file.startsWith(root) ? root.relativize(file).toString() : file.toString();
    }

    private static Path real(Path path) {
        try {
            return Files.exists(path) ? path.toRealPath() : path;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
