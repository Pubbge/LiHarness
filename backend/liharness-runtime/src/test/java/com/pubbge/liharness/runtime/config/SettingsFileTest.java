package com.pubbge.liharness.runtime.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.kernel.ConfigurationException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsFileTest {

    @TempDir
    Path home;

    @Test
    void treatsMissingFileAsEmpty() {
        assertEquals(Settings.EMPTY, new SettingsFile(home.resolve("settings.yaml")).read());
    }

    @Test
    void writesAndReadsBack() {
        SettingsFile file = new SettingsFile(home.resolve("settings.yaml"));

        file.writeDefaultModel("deepseek/deepseek-chat");
        file.writePluginEnabled("time", false);
        file.writePluginConfig("mcp", Map.of("servers", List.of(Map.of("id", "fs"))));

        Settings settings = file.read();
        assertEquals("deepseek/deepseek-chat", settings.defaultModel());
        assertEquals(Set.of("time"), settings.disabledPlugins());
        assertEquals(List.of(Map.of("id", "fs")), settings.plugin("mcp").get("servers"));
    }

    @Test
    void rejectsMalformedYaml() throws Exception {
        Path path = home.resolve("settings.yaml");
        Files.writeString(path, "plugins: [unclosed");

        assertThrows(ConfigurationException.class, () -> new SettingsFile(path).read());
    }

    @Test
    void resolvesPlaceholdersOnDemand() {
        CredentialsFile credentials = new CredentialsFile(home.resolve(".credentials.yaml"));
        credentials.save("mcp.github", "ghp_x");
        MapPluginConfig config = new MapPluginConfig("mcp", Map.of(), credentials, name -> "HOME".equals(name) ? "/h" : null);

        assertEquals("Bearer ghp_x at /h", config.resolve("Bearer ${credential:mcp.github} at ${env:HOME}"));
        ConfigurationException missing = assertThrows(ConfigurationException.class,
            () -> config.resolve("${credential:mcp.linear}"));
        assertTrue(missing.getMessage().contains("mcp.linear"));
    }

    @Test
    void bindsSectionToRecordIgnoringUnknownFields() {
        record Limits(Integer threshold, String mode) {
        }
        MapPluginConfig config = new MapPluginConfig("x", Map.of("threshold", 16, "extra", true), null, name -> null);

        assertEquals(new Limits(16, null), config.bind(Limits.class));
    }
}
