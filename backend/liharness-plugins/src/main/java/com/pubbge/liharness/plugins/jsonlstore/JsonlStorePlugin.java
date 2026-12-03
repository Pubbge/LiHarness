package com.pubbge.liharness.plugins.jsonlstore;

import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import com.pubbge.liharness.session.SessionStore;

/** 把会话保存为插件数据目录下的 JSONL 文件，每个会话一个文件，重启后会话还在。 */
public final class JsonlStorePlugin implements Plugin {

    @Override
    public String id() {
        return "jsonl-store";
    }

    @Override
    public String description() {
        return "把会话保存到磁盘，重启后还在";
    }

    @Override
    public void apply(PluginContext context) {
        context.provide(SessionStore.class, new JsonlSessionStore(context.dataDirectory().resolve("sessions")));
    }
}
