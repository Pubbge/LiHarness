package com.pubbge.liharness.runtime;

import com.pubbge.liharness.kernel.Credentials;
import com.pubbge.liharness.kernel.Extension;
import com.pubbge.liharness.kernel.ExtensionPoint;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.runtime.config.CredentialsFile;
import com.pubbge.liharness.runtime.config.SettingsFile;
import com.pubbge.liharness.runtime.kernel.EventBus;
import com.pubbge.liharness.runtime.kernel.ExtensionRegistry;
import com.pubbge.liharness.runtime.kernel.PluginHost;
import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
import com.pubbge.liharness.runtime.llm.ProviderModelCatalog;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 一个运行中的 LiHarness 实例：内核、内核服务和已安装的插件。
 *
 * <p>启动时先把内核服务（{@link Credentials}、{@link ModelCatalog}）注册到服务表，再按顺序安装插件。
 * 外层（如 HTTP 服务）只通过这个类访问内核。
 */
public final class Harness implements AutoCloseable {

    private final SettingsFile settings;
    private final CredentialsFile credentials;
    private final EventBus events;
    private final ExtensionRegistry extensions;
    private final ServiceRegistry services;
    private final PluginHost plugins;
    private final ModelCatalog models;

    private Harness(Builder builder) {
        this.settings = new SettingsFile(builder.home.resolve("settings.yaml"));
        this.credentials = new CredentialsFile(builder.home.resolve(".credentials.yaml"));
        this.events = new EventBus();
        this.extensions = new ExtensionRegistry();
        this.services = new ServiceRegistry(events);
        this.models = new ProviderModelCatalog(extensions.extensions(ExtensionPoints.MODEL_PROVIDER), settings);
        this.plugins = new PluginHost(extensions, services, events, settings, credentials,
            builder.home.resolve("plugins"));

        services.provide(Credentials.class, credentials);
        services.provide(ModelCatalog.class, models);
        builder.plugins.forEach(plugins::install);
    }

    public static Builder builder() {
        return new Builder();
    }

    public SettingsFile settings() {
        return settings;
    }

    public CredentialsFile credentials() {
        return credentials;
    }

    public PluginHost plugins() {
        return plugins;
    }

    public ModelCatalog models() {
        return models;
    }

    public <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point) {
        return extensions.extensions(point);
    }

    /** 当前生效的某类服务，可能由插件提供。 */
    public <T> Optional<T> service(Class<T> type) {
        return services.find(type);
    }

    /** 订阅插件状态等事件。 */
    public EventBus events() {
        return events;
    }

    /** 按启动的逆序停用插件。 */
    @Override
    public void close() {
        plugins.close();
    }

    public static final class Builder {

        private Path home;
        private final List<Plugin> plugins = new ArrayList<>();

        private Builder() {
        }

        /** 配置与数据目录，通常是 {@code ~/.liharness}。 */
        public Builder home(Path home) {
            this.home = home;
            return this;
        }

        /** 按给定顺序安装。 */
        public Builder plugins(List<? extends Plugin> plugins) {
            this.plugins.addAll(plugins);
            return this;
        }

        public Harness start() {
            Objects.requireNonNull(home, "home");
            return new Harness(this);
        }
    }
}
