package com.pubbge.liharness.runtime;

import com.pubbge.liharness.agent.Agent;
import com.pubbge.liharness.kernel.Credentials;
import com.pubbge.liharness.kernel.Extension;
import com.pubbge.liharness.kernel.ExtensionPoint;
import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Extensions;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.llm.ModelCatalog;
import com.pubbge.liharness.prompt.SystemPromptAssembler;
import com.pubbge.liharness.runtime.agent.TurnRunner;
import com.pubbge.liharness.runtime.config.CredentialsFile;
import com.pubbge.liharness.runtime.config.SettingsFile;
import com.pubbge.liharness.runtime.kernel.EventBus;
import com.pubbge.liharness.runtime.kernel.ExtensionRegistry;
import com.pubbge.liharness.runtime.kernel.PluginHost;
import com.pubbge.liharness.runtime.kernel.ServiceRegistry;
import com.pubbge.liharness.runtime.llm.ProviderModelCatalog;
import com.pubbge.liharness.runtime.prompt.OrderedSystemPromptAssembler;
import com.pubbge.liharness.runtime.session.EventSourcedSessions;
import com.pubbge.liharness.runtime.tool.ToolPipeline;
import com.pubbge.liharness.session.Sessions;
import com.pubbge.liharness.tool.ToolInvoker;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 一个运行中的 LiHarness 实例：内核、内核服务和已安装的插件。
 *
 * <p>启动时先把内核服务（{@link Credentials}、{@link Sessions}、{@link ToolInvoker}、{@link ModelCatalog}、
 * {@link SystemPromptAssembler}）注册到服务表，再按顺序安装插件。外层（如 HTTP 服务）只通过这个类访问内核。
 */
public final class Harness implements AutoCloseable {

    private final Path workspace;
    private final SettingsFile settings;
    private final CredentialsFile credentials;
    private final EventBus events;
    private final ExtensionRegistry extensions;
    private final ServiceRegistry services;
    private final PluginHost plugins;
    private final Sessions sessions;
    private final ModelCatalog models;
    private final TurnRunner turns;

    private Harness(Builder builder) {
        this.workspace = builder.workspace;
        this.settings = new SettingsFile(builder.home.resolve("settings.yaml"));
        this.credentials = new CredentialsFile(builder.home.resolve(".credentials.yaml"));
        this.events = new EventBus();
        this.extensions = new ExtensionRegistry();
        this.services = new ServiceRegistry(events);
        this.sessions = new EventSourcedSessions(services, events, Clock.systemUTC());
        this.models = new ProviderModelCatalog(extensions.extensions(ExtensionPoints.MODEL_PROVIDER), settings);
        this.turns = new TurnRunner(sessions, extensions.extensions(ExtensionPoints.AGENT),
            extensions.extensions(ExtensionPoints.CONTENT_GUARD), Executors.newCachedThreadPool(new TurnThreads()),
            workspace);
        this.plugins = new PluginHost(extensions, services, events, settings, credentials,
            builder.home.resolve("plugins"));

        services.provide(Credentials.class, credentials);
        services.provide(Sessions.class, sessions);
        services.provide(ModelCatalog.class, models);
        services.provide(ToolInvoker.class, new ToolPipeline(extensions.extensions(ExtensionPoints.TOOL),
            extensions.extensions(ExtensionPoints.TOOL_INTERCEPTOR)));
        services.provide(SystemPromptAssembler.class,
            new OrderedSystemPromptAssembler(extensions.extensions(ExtensionPoints.PROMPT_SECTION)));
        builder.plugins.forEach(plugins::install);
    }

    public static Builder builder() {
        return new Builder();
    }

    public Path workspace() {
        return workspace;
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

    public Sessions sessions() {
        return sessions;
    }

    public ModelCatalog models() {
        return models;
    }

    public Extensions<Agent> agents() {
        return extensions.extensions(ExtensionPoints.AGENT);
    }

    public <T extends Extension> Extensions<T> extensions(ExtensionPoint<T> point) {
        return extensions.extensions(point);
    }

    /** 当前生效的某类服务，可能由插件提供。 */
    public <T> Optional<T> service(Class<T> type) {
        return services.find(type);
    }

    public TurnRunner turns() {
        return turns;
    }

    /** 订阅会话记录、实时进度、插件状态等事件。 */
    public EventBus events() {
        return events;
    }

    /** 取消进行中的回合，再按启动的逆序停用插件。 */
    @Override
    public void close() {
        turns.close();
        plugins.close();
    }

    public static final class Builder {

        private Path home;
        private Path workspace;
        private final List<Plugin> plugins = new ArrayList<>();

        private Builder() {
        }

        /** 配置与数据目录，通常是 {@code ~/.liharness}。 */
        public Builder home(Path home) {
            this.home = home;
            return this;
        }

        public Builder workspace(Path workspace) {
            this.workspace = workspace;
            return this;
        }

        /** 按给定顺序安装。 */
        public Builder plugins(List<? extends Plugin> plugins) {
            this.plugins.addAll(plugins);
            return this;
        }

        public Harness start() {
            Objects.requireNonNull(home, "home");
            Objects.requireNonNull(workspace, "workspace");
            return new Harness(this);
        }
    }

    /** 回合线程：守护线程，带编号便于在日志和线程转储中辨认。 */
    private static final class TurnThreads implements ThreadFactory {

        private final AtomicInteger counter = new AtomicInteger();

        @Override
        public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, "liharness-turn-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
