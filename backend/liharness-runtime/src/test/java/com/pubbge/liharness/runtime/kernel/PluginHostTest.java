package com.pubbge.liharness.runtime.kernel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.runtime.config.CredentialsFile;
import com.pubbge.liharness.runtime.config.SettingsFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PluginHostTest {

    @TempDir
    Path home;

    private final List<String> log = new ArrayList<>();
    private EventBus events;
    private ServiceRegistry services;
    private SettingsFile settings;
    private PluginHost host;

    interface Store {
    }

    @BeforeEach
    void setUp() {
        events = new EventBus();
        services = new ServiceRegistry(events);
        settings = new SettingsFile(home.resolve("settings.yaml"));
        host = new PluginHost(new ExtensionRegistry(), services, events, settings,
            new CredentialsFile(home.resolve(".credentials.yaml")), home.resolve("plugins"));
    }

    @Test
    void startsDependentAfterItsDependencyAppears() {
        host.install(new Consumer("user"));
        assertEquals(PluginState.WAITING, host.status("user").state());

        host.install(new Provider("store"));

        assertEquals(PluginState.ACTIVE, host.status("store").state());
        assertEquals(PluginState.ACTIVE, host.status("user").state());
        assertEquals(List.of("apply store", "apply user"), log);
    }

    @Test
    void stopsDependentsBeforeTheProviderAndRestartsThemLater() {
        host.install(new Provider("store"));
        host.install(new Consumer("user"));
        log.clear();

        host.disable("store");

        assertEquals(List.of("dispose user", "dispose store"), log);
        assertEquals(PluginState.WAITING, host.status("user").state());
        assertEquals(PluginState.DISABLED, host.status("store").state());

        host.enable("store");
        assertEquals(PluginState.ACTIVE, host.status("user").state());
    }

    @Test
    void keepsDependentRunningWhenAnotherProviderRemains() {
        host.install(new Provider("store-a"));
        host.install(new Provider("store-b"));
        host.install(new Consumer("user"));
        log.clear();

        host.disable("store-b");

        assertEquals(List.of("dispose store-b"), log);
        assertEquals(PluginState.ACTIVE, host.status("user").state());
    }

    @Test
    void rollsBackRegistrationsWhenApplyFails() {
        host.install(new Plugin() {
            @Override
            public String id() {
                return "broken";
            }

            @Override
            public void apply(PluginContext context) {
                context.provide(Store.class, new Store() { });
                context.onDispose(() -> log.add("dispose broken"));
                throw new IllegalStateException("boom");
            }
        });

        assertEquals(PluginState.FAILED, host.status("broken").state());
        assertEquals("boom", host.status("broken").error());
        assertTrue(services.find(Store.class).isEmpty());
        assertEquals(List.of("dispose broken"), log);
    }

    @Test
    void reappliesOnlyThePluginWhoseConfigChanged() {
        host.install(new Provider("store"));
        host.install(new Provider("other"));
        log.clear();

        settings.writePluginConfig("store", Map.of("size", 3));
        host.reloadSettings();

        assertEquals(List.of("dispose store", "apply store"), log);
    }

    @Test
    void respectsDisabledPluginsFromSettings() {
        settings.writePluginEnabled("store", false);

        host.install(new Provider("store"));

        assertEquals(PluginState.DISABLED, host.status("store").state());
        assertTrue(log.isEmpty());
    }

    @Test
    void closesInReverseActivationOrder() {
        host.install(new Provider("store"));
        host.install(new Consumer("user"));
        log.clear();

        host.close();

        assertEquals(List.of("dispose user", "dispose store"), log);
    }

    private final class Provider implements Plugin {

        private final String id;

        Provider(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public void apply(PluginContext context) {
            log.add("apply " + id);
            context.onDispose(() -> log.add("dispose " + id));
            context.provide(Store.class, new Store() { });
        }
    }

    private final class Consumer implements Plugin {

        private final String id;

        Consumer(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public Set<Class<?>> requires() {
            return Set.of(Store.class);
        }

        @Override
        public void apply(PluginContext context) {
            context.service(Store.class);
            log.add("apply " + id);
            context.onDispose(() -> log.add("dispose " + id));
        }
    }
}
