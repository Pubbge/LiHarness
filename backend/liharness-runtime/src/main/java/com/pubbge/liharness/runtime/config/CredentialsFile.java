package com.pubbge.liharness.runtime.config;

import com.pubbge.liharness.kernel.Credentials;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

/**
 * 内核提供的 {@link Credentials}，存放在 {@code <home>/.credentials.yaml}，每次写入都把权限设为仅当前用户可读写。
 *
 * <p>线程安全。每次读取都直接读文件，用户手动编辑后立即生效。
 */
public final class CredentialsFile implements Credentials {

    private final Path path;

    public CredentialsFile(Path path) {
        this.path = path;
    }

    public Path path() {
        return path;
    }

    @Override
    public synchronized Optional<String> find(String key) {
        Object value = YamlFiles.read(path).get(key);
        return value == null || String.valueOf(value).isBlank() ? Optional.empty() : Optional.of(String.valueOf(value));
    }

    @Override
    public synchronized void save(String key, String value) {
        Map<String, Object> all = YamlFiles.read(path);
        all.put(key, value);
        YamlFiles.write(path, all, true);
    }

    @Override
    public synchronized void remove(String key) {
        Map<String, Object> all = YamlFiles.read(path);
        if (all.remove(key) != null) {
            YamlFiles.write(path, all, true);
        }
    }
}
