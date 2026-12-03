package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Credentials;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.Registration;
import com.pubbge.liharness.runtime.config.MapPluginConfig;
import com.pubbge.liharness.runtime.config.Settings;
import com.pubbge.liharness.runtime.config.SettingsFile;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 管理插件的生命周期：安装、按依赖启动、停用、配置变化时重新应用。
 *
 * <p>状态只在持有锁时变更。依赖的服务出现或消失时自动启停相关插件：停用一个插件前，
 * 先停掉会因此失去依赖的插件；全部关闭时按启动的逆序进行。
 *
 * <p>插件在 {@code apply} 中提供服务会触发新一轮评估；正在评估时的再次请求只做标记，
 * 由当前这一轮在结束前重新评估，避免重入。
 */
public final class PluginHost implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(PluginHost.class.getName());

    private final ExtensionRegistry extensions;
    private final ServiceRegistry services;
    private final EventBus events;
    private final SettingsFile settings;
    private final Credentials credentials;
    private final Path dataRoot;
    private final Registration serviceWatch;

    private final Object lock = new Object();
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final List<Entry> activationOrder = new ArrayList<>();
    private boolean reconciling;
    private boolean dirty;

    public PluginHost(ExtensionRegistry extensions, ServiceRegistry services, EventBus events, SettingsFile settings,
            Credentials credentials, Path dataRoot) {
        this.extensions = extensions;
        this.services = services;
        this.events = events;
        this.settings = settings;
        this.credentials = credentials;
        this.dataRoot = dataRoot;
        this.serviceWatch = events.subscribe(ServiceRegistry.ServiceChanged.class, changed -> reconcile());
    }

    /**
     * 安装插件。若未在 settings.yaml 中被停用且依赖已满足，立即应用。
     *
     * @throws IllegalStateException 已有同 id 的插件
     */
    public void install(Plugin plugin) {
        synchronized (lock) {
            if (entries.containsKey(plugin.id())) {
                throw new IllegalStateException("已经安装了 id 为 " + plugin.id() + " 的插件");
            }
            Entry entry = new Entry(plugin);
            entries.put(plugin.id(), entry);
            entry.state = readSettings().disabledPlugins().contains(plugin.id()) ? PluginState.DISABLED : PluginState.WAITING;
            announce(entry);
        }
        reconcile();
    }

    /**
     * 启用并保存到 settings.yaml。失败过的插件也会重新尝试。
     *
     * @throws IllegalArgumentException 没有这个插件
     */
    public PluginStatus enable(String pluginId) {
        settings.writePluginEnabled(pluginId, true);
        synchronized (lock) {
            Entry entry = entry(pluginId);
            if (entry.state == PluginState.DISABLED || entry.state == PluginState.FAILED) {
                entry.state = PluginState.WAITING;
                entry.error = null;
                announce(entry);
            }
        }
        reconcile();
        return status(pluginId);
    }

    /**
     * 停用并保存到 settings.yaml，撤销该插件的全部注册。
     *
     * @throws IllegalArgumentException 没有这个插件
     */
    public PluginStatus disable(String pluginId) {
        settings.writePluginEnabled(pluginId, false);
        synchronized (lock) {
            Entry entry = entry(pluginId);
            deactivate(entry);
            entry.state = PluginState.DISABLED;
            entry.error = null;
            announce(entry);
        }
        reconcile();
        return status(pluginId);
    }

    /** 重新读取 settings.yaml：按停用列表启停插件，对配置发生变化的插件重新应用。 */
    public void reloadSettings() {
        Settings current = readSettings();
        synchronized (lock) {
            for (Entry entry : entries.values()) {
                String id = entry.plugin.id();
                boolean disabled = current.disabledPlugins().contains(id);
                boolean configChanged = !Objects.equals(current.plugin(id), entry.appliedConfig);
                if (disabled && entry.state != PluginState.DISABLED) {
                    deactivate(entry);
                    entry.state = PluginState.DISABLED;
                    announce(entry);
                } else if (!disabled && entry.state == PluginState.DISABLED) {
                    entry.state = PluginState.WAITING;
                    announce(entry);
                } else if (configChanged && (entry.state == PluginState.ACTIVE || entry.state == PluginState.FAILED)) {
                    deactivate(entry);
                    entry.state = PluginState.WAITING;
                    entry.error = null;
                    announce(entry);
                }
            }
        }
        reconcile();
    }

    /** 全部插件，按安装顺序排列。 */
    public List<PluginStatus> statuses() {
        synchronized (lock) {
            return entries.values().stream().map(Entry::status).toList();
        }
    }

    /**
     * @throws IllegalArgumentException 没有这个插件
     */
    public PluginStatus status(String pluginId) {
        synchronized (lock) {
            return entry(pluginId).status();
        }
    }

    /** 按启动的逆序停用全部插件。 */
    @Override
    public void close() {
        serviceWatch.close();
        synchronized (lock) {
            List<Entry> order = new ArrayList<>(activationOrder);
            Collections.reverse(order);
            for (Entry entry : order) {
                deactivate(entry);
                entry.state = PluginState.WAITING;
            }
        }
    }

    /** 让每个插件的状态与当前可用的服务一致，直到不再变化。 */
    private void reconcile() {
        synchronized (lock) {
            if (reconciling) {
                dirty = true;
                return;
            }
            reconciling = true;
            try {
                do {
                    dirty = false;
                    List<Entry> active = new ArrayList<>(activationOrder);
                    Collections.reverse(active);
                    for (Entry entry : active) {
                        if (entry.state == PluginState.ACTIVE && !services.hasAll(entry.plugin.requires())) {
                            deactivate(entry);
                            entry.state = PluginState.WAITING;
                            announce(entry);
                        }
                    }
                    for (Entry entry : List.copyOf(entries.values())) {
                        if (entry.state == PluginState.WAITING && services.hasAll(entry.plugin.requires())) {
                            activate(entry);
                        }
                    }
                } while (dirty);
            } finally {
                reconciling = false;
            }
        }
    }

    private void activate(Entry entry) {
        String id = entry.plugin.id();
        Map<String, Object> config = readSettings().plugin(id);
        PluginScope scope = new PluginScope(id);
        ScopedPluginContext context = new ScopedPluginContext(entry.plugin, scope, extensions, services, events,
            new MapPluginConfig(id, config, credentials, System::getenv), dataRoot.resolve(id));
        entry.appliedConfig = config;
        try {
            entry.plugin.apply(context);
            entry.scope = scope;
            entry.context = context;
            entry.state = PluginState.ACTIVE;
            entry.error = null;
            activationOrder.add(entry);
        } catch (Exception | LinkageError e) {
            scope.close();
            entry.state = PluginState.FAILED;
            entry.error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            LOG.log(Level.WARNING, "插件 " + id + " 启动失败", e);
        }
        announce(entry);
    }

    /** 撤销插件的全部注册。会因此失去依赖的插件先被停用。调用方负责设置之后的状态。 */
    private void deactivate(Entry entry) {
        if (entry.state != PluginState.ACTIVE) {
            return;
        }
        Set<Class<?>> provided = entry.context.providedServices();
        List<Entry> dependents = new ArrayList<>(activationOrder);
        Collections.reverse(dependents);
        for (Entry other : dependents) {
            if (other != entry && other.state == PluginState.ACTIVE && losesDependency(other, provided)) {
                deactivate(other);
                other.state = PluginState.WAITING;
                announce(other);
            }
        }
        activationOrder.remove(entry);
        entry.scope.close();
        entry.scope = null;
        entry.context = null;
    }

    /** 只有当某个依赖仅由即将停用的插件提供时，才算失去依赖。 */
    private boolean losesDependency(Entry dependent, Set<Class<?>> provided) {
        return dependent.plugin.requires().stream().anyMatch(t -> provided.contains(t) && services.providerCount(t) <= 1);
    }

    private Settings readSettings() {
        try {
            return settings.read();
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "读取 settings.yaml 失败，按空配置处理：" + e.getMessage());
            return Settings.EMPTY;
        }
    }

    private Entry entry(String pluginId) {
        Entry entry = entries.get(pluginId);
        if (entry == null) {
            throw new IllegalArgumentException("没有 id 为 " + pluginId + " 的插件");
        }
        return entry;
    }

    private void announce(Entry entry) {
        events.publish(new PluginStateChanged(entry.status()));
    }

    private static final class Entry {

        final Plugin plugin;
        PluginState state;
        String error;
        PluginScope scope;
        ScopedPluginContext context;
        Map<String, Object> appliedConfig;

        Entry(Plugin plugin) {
            this.plugin = plugin;
        }

        PluginStatus status() {
            return new PluginStatus(plugin.id(), plugin.description(), state, error);
        }
    }
}
