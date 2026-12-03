package com.pubbge.liharness.plugins.web;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.regex.Pattern;

/** 抓取网页并提取正文：去掉脚本、样式和标签，合并空白。 */
final class WebFetchTool implements Tool {

    private static final int MAX_CHARS = 8000;
    private static final Pattern INVISIBLE = Pattern.compile("(?is)<(script|style|noscript|svg)[^>]*>.*?</\\1>|<!--.*?-->");
    private static final Pattern BLOCK = Pattern.compile("(?i)<(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");

    private final HttpClient http;

    WebFetchTool(HttpClient http) {
        this.http = http;
    }

    @Override
    public String name() {
        return "web_fetch";
    }

    @Override
    public String description() {
        return "抓取网页并提取正文文本，用于阅读文档、查资料。最多返回 8000 个字符。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"url":{"type":"string","description":"完整的 http 或 https 地址"}},"required":["url"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) throws Exception {
        URI uri = URI.create(arguments.string("url").strip());
        if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
            return ToolResult.error("只支持 http 和 https 地址");
        }
        HttpRequest request = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(20))
            .header("User-Agent", "LiHarness/0.1")
            .GET()
            .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) {
            return ToolResult.error("请求失败：HTTP " + response.statusCode());
        }
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        String text = contentType.contains("html") ? extractText(response.body()) : response.body().strip();
        return ToolResult.ok(text.length() > MAX_CHARS ? text.substring(0, MAX_CHARS) + "\n…（已截断）" : text);
    }

    static String extractText(String html) {
        String text = INVISIBLE.matcher(html).replaceAll(" ");
        text = BLOCK.matcher(text).replaceAll("\n");
        text = TAG.matcher(text).replaceAll(" ");
        text = text.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&amp;", "&");
        return text.lines().map(l -> l.replaceAll("\\s+", " ").strip()).filter(l -> !l.isEmpty())
            .reduce((a, b) -> a + "\n" + b).orElse("");
    }
}
