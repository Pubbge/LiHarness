package com.pubbge.liharness.runtime.config;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * {@code <home>/settings.yaml} 的读写。文件不存在时视为 {@link Settings#EMPTY}。
 *
 * <p>线程安全。读取结果按文件修改时间缓存，用户用编辑器改过文件后下次读取即可看到。
 * 通过本类写入时会重新排版整个文件，手写的注释不会保留。
 */
public final class SettingsFile {

    private final Path path;
    private Settings cached;
    private FileTime cachedTime;

    public SettingsFile(Path path) {
        this.path = path;
    }

    public Path path() {
        return path;
    }

    /**
     * @throws ConfigurationException 文件不是合法的 YAML，或字段类型不对
     */
    public synchronized Settings read() {
        FileTime time = modifiedTime();
        if (cached != null && Objects.equals(time, cachedTime)) {
            return cached;
        }
        cached = parse(YamlFiles.read(path));
        cachedTime = time;
        return cached;
    }

    public void writeDefaultModel(String model) {
        update(root -> {
            if (model == null) {
                root.remove("defaultModel");
            } else {
                root.put("defaultModel", model);
            }
        });
    }

    public void writePluginEnabled(String pluginId, boolean enabled) {
        update(root -> {
            Set<String> disabled = new LinkedHashSet<>(strings(root.get("disabledPlugins"), "disabledPlugins"));
            if (enabled) {
                disabled.remove(pluginId);
            } else {
                disabled.add(pluginId);
            }
            if (disabled.isEmpty()) {
                root.remove("disabledPlugins");
            } else {
                root.put("disabledPlugins", new ArrayList<>(disabled));
            }
        });
    }

    /** 替换某个插件的整节配置；传入空 Map 时删除这一节。 */
    public void writePluginConfig(String pluginId, Map<String, Object> config) {
        update(root -> {
            Map<String, Object> plugins = section(root.get("plugins"), "plugins");
            if (config.isEmpty()) {
                plugins.remove(pluginId);
            } else {
                plugins.put(pluginId, new LinkedHashMap<>(config));
            }
            if (plugins.isEmpty()) {
                root.remove("plugins");
            } else {
                root.put("plugins", plugins);
            }
        });
    }

    private synchronized void update(Consumer<Map<String, Object>> change) {
        Map<String, Object> root = YamlFiles.read(path);
        change.accept(root);
        YamlFiles.write(path, root, false);
        cached = null;
    }

    private FileTime modifiedTime() {
        try {
            return Files.exists(path) ? Files.getLastModifiedTime(path) : null;
        } catch (IOException e) {
            return null;
        }
    }

    private static Settings parse(Map<String, Object> root) {
        Object model = root.get("defaultModel");
        if (model != null && !(model instanceof String)) {
            throw new ConfigurationException("settings.yaml 中的 defaultModel 应为 服务商/模型 形式的字符串");
        }
        Map<String, Map<String, Object>> plugins = new LinkedHashMap<>();
        section(root.get("plugins"), "plugins").forEach((id, value) -> plugins.put(id, section(value, "plugins." + id)));
        String defaultModel = model == null || ((String) model).isBlank() ? null : ((String) model).trim();
        return new Settings(defaultModel, Set.copyOf(strings(root.get("disabledPlugins"), "disabledPlugins")), plugins);
    }

    private static Map<String, Object> section(Object value, String name) {
        if (value == null) {
            return new LinkedHashMap<>();
        }
        if (value instanceof Map<?, ?> map) {
            return YamlFiles.stringKeys(map);
        }
        throw new ConfigurationException("settings.yaml 中的 " + name + " 应为键值对");
    }

    private static List<String> strings(Object value, String name) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof Collection<?> items) {
            return items.stream().map(String::valueOf).toList();
        }
        throw new ConfigurationException("settings.yaml 中的 " + name + " 应为列表");
    }
}
