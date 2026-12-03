package com.pubbge.liharness.runtime.kernel;

import com.pubbge.liharness.kernel.Registration;
import java.lang.System.Logger.Level;
import java.util.ArrayDeque;
import java.util.Deque;

/** 记录一个插件的全部注册和清理动作，关闭时按逆序撤销。关闭后不再接受新的注册。 */
final class PluginScope implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(PluginScope.class.getName());

    private final String pluginId;
    private final Deque<Registration> registrations = new ArrayDeque<>();
    private boolean closed;

    PluginScope(String pluginId) {
        this.pluginId = pluginId;
    }

    /**
     * @throws IllegalStateException 作用域已关闭
     */
    synchronized Registration track(Registration registration) {
        if (closed) {
            registration.close();
            throw new IllegalStateException("插件 " + pluginId + " 已停用，不能再注册");
        }
        registrations.push(registration);
        return registration;
    }

    /** 逆序撤销。单个撤销失败会被记录，不影响其余撤销。 */
    @Override
    public void close() {
        Deque<Registration> toClose;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            toClose = new ArrayDeque<>(registrations);
            registrations.clear();
        }
        for (Registration registration : toClose) {
            try {
                registration.close();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "撤销插件 " + pluginId + " 的注册时出错", e);
            }
        }
    }
}
