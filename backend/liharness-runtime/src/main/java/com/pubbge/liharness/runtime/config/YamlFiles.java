package com.pubbge.liharness.runtime.config;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.Map;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

/** YAML 文件的读取与原子写入。 */
final class YamlFiles {

    private YamlFiles() {
    }

    /** 文件不存在或为空时返回空 Map。 */
    static Map<String, Object> read(Path path) {
        if (!Files.exists(path)) {
            return new LinkedHashMap<>();
        }
        try {
            Object loaded = new Yaml().load(Files.readString(path, StandardCharsets.UTF_8));
            if (loaded == null) {
                return new LinkedHashMap<>();
            }
            if (!(loaded instanceof Map<?, ?> map)) {
                throw new ConfigurationException(path + " 的顶层必须是键值对");
            }
            return stringKeys(map);
        } catch (YAMLException e) {
            throw new ConfigurationException(path + " 不是合法的 YAML：" + e.getMessage(), e);
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取 " + path, e);
        }
    }

    /** 先写临时文件再整体替换，写到一半崩溃也不会留下残缺的文件。 */
    static void write(Path path, Map<String, Object> content, boolean ownerOnly) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setAllowUnicode(true);
        String text = content.isEmpty() ? "" : new Yaml(options).dump(content);
        try {
            Files.createDirectories(path.toAbsolutePath().getParent());
            Path temp = Files.createTempFile(path.toAbsolutePath().getParent(), path.getFileName().toString(), ".tmp");
            if (ownerOnly) {
                restrictToOwner(temp);
            }
            Files.writeString(temp, text, StandardCharsets.UTF_8);
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("无法写入 " + path, e);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> stringKeys(Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        map.forEach((k, v) -> out.put(String.valueOf(k), v instanceof Map<?, ?> m ? stringKeys(m) : v));
        return out;
    }

    private static void restrictToOwner(Path file) throws IOException {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException e) {
            // Windows 等不支持 POSIX 权限的文件系统，依赖用户目录本身的访问控制
        }
    }
}
