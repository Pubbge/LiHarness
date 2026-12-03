package com.pubbge.liharness.server.web;

import com.pubbge.liharness.runtime.Harness;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/** 修改某个插件在 settings.yaml 中的配置节，然后让插件宿主重新应用发生变化的插件。 */
@Component
class PluginConfigEditor {

    private final Harness harness;

    PluginConfigEditor(Harness harness) {
        this.harness = harness;
    }

    Map<String, Object> read(String pluginId) {
        return new LinkedHashMap<>(harness.settings().read().plugin(pluginId));
    }

    synchronized void update(String pluginId, Consumer<Map<String, Object>> change) {
        Map<String, Object> config = read(pluginId);
        change.accept(config);
        harness.settings().writePluginConfig(pluginId, config);
        harness.plugins().reloadSettings();
    }
}
