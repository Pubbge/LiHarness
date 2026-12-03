package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Extension;
import com.pubbge.liharness.kernel.ExtensionPoint;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.kernel.Registration;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

/** 交给单个插件的 {@link PluginContext}，所有注册都记入该插件的 {@link PluginScope}。 */
final class ScopedPluginContext implements PluginContext {

    private final Plugin plugin;
    private final PluginScope scope;
    private final ExtensionRegistry extensions;
    private final ServiceRegistry services;
    private final EventBus events;
    private final Set<Class<?>> provided = new HashSet<>();

    ScopedPluginContext(Plugin plugin, PluginScope scope, ExtensionRegistry extensions, ServiceRegistry services,
            EventBus events) {
        this.plugin = plugin;
        this.scope = scope;
        this.extensions = extensions;
        this.services = services;
        this.events = events;
    }

    @Override
    public String pluginId() {
        return plugin.id();
    }

    @Override
    public <T> T service(Class<T> type) {
        if (!plugin.requires().contains(type)) {
            throw new IllegalArgumentException("插件 " + plugin.id() + " 没有在 requires() 中声明 " + type.getSimpleName());
        }
        return services.find(type)
            .orElseThrow(() -> new IllegalStateException(type.getSimpleName() + " 当前不可用"));
    }

    @Override
    public <T> Registration provide(Class<T> type, T service) {
        synchronized (provided) {
            provided.add(type);
        }
        return scope.track(services.provide(type, service));
    }

    @Override
    public <T extends Extension> Registration register(ExtensionPoint<T> point, T extension) {
        return scope.track(extensions.register(point, extension));
    }

    @Override
    public <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point) {
        return extensions.extensions(point);
    }

    @Override
    public <E> Registration on(Class<E> eventType, Consumer<? super E> listener) {
        return scope.track(events.subscribe(eventType, listener));
    }

    @Override
    public void onDispose(Runnable cleanup) {
        scope.track(cleanup::run);
    }

    /** 本插件提供过的服务类型，宿主据此找出依赖它的插件。 */
    Set<Class<?>> providedServices() {
        synchronized (provided) {
            return Set.copyOf(provided);
        }
    }
}
