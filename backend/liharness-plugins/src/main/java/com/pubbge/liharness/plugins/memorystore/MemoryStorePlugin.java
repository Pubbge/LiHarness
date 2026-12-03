package com.pubbge.liharness.plugins.memorystore;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.session.SessionStore;

/**
 * 提供内存中的 {@link SessionStore}，重启后会话丢失。用于测试，或不希望在磁盘上留下记录的场景；
 * 与 jsonl-store 同时启用时，后启动的那个生效。
 */
public final class MemoryStorePlugin implements Plugin {

    @Override
    public String id() {
        return "memory-store";
    }

    @Override
    public String description() {
        return "把会话保存在内存中，重启后丢失";
    }

    @Override
    public void apply(PluginContext context) {
        context.provide(SessionStore.class, new InMemorySessionStore());
    }
}
