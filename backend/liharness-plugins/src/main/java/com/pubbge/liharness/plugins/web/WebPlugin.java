package com.pubbge.liharness.plugins.web;

import com.pubbge.liharness.kernel.ExtensionPoints;
import com.pubbge.liharness.kernel.Plugin;
import com.pubbge.liharness.kernel.PluginContext;
import java.net.http.HttpClient;
import java.time.Duration;

/** 登记 web_fetch 工具。 */
public final class WebPlugin implements Plugin {

    @Override
    public String id() {
        return "web";
    }

    @Override
    public String description() {
        return "抓取网页正文";
    }

    @Override
    public void apply(PluginContext context) {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
        context.register(ExtensionPoints.TOOL, new WebFetchTool(http));
    }
}
