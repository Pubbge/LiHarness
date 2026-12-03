package com.pubbge.liharness.server;

import static org.junit.jupiter.api.Assertions.*;

import com.pubbge.liharness.kernel.ConfigurationException;
import com.pubbge.liharness.llm.ModelId;
import com.pubbge.liharness.plugins.BuiltinPlugins;
import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.kernel.PluginState;
import com.pubbge.liharness.runtime.kernel.PluginStatus;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HarnessTest {

    @TempDir
    Path home;

    @Test
    void builtinPluginsStartActive() {
        try (Harness harness = Harness.builder().home(home).workspace(home).plugins(BuiltinPlugins.all()).start()) {
            assertEquals(BuiltinPlugins.all().size(), harness.plugins().statuses().size());
            assertTrue(harness.plugins().statuses().stream().allMatch(s -> s.state() == PluginState.ACTIVE));
        }
    }

    @Test
    void disablingPluginsSwitchesModelWithoutRestart() {
        try (Harness harness = Harness.builder().home(home).workspace(home).plugins(BuiltinPlugins.all()).start()) {
            harness.plugins().disable("openai");
            assertEquals(new ModelId("mock", "echo"), harness.models().defaultModel());

            PluginStatus mock = harness.plugins().disable("mock");
            assertEquals(PluginState.DISABLED, mock.state());
            assertThrows(ConfigurationException.class, () -> harness.models().defaultModel());

            harness.plugins().enable("mock");
            assertEquals(new ModelId("mock", "echo"), harness.models().defaultModel());
        }
    }

    @Test
    void unknownPluginIsRejected() {
        try (Harness harness = Harness.builder().home(home).workspace(home).plugins(BuiltinPlugins.all()).start()) {
            assertThrows(IllegalArgumentException.class, () -> harness.plugins().disable("unknown"));
        }
    }
}
