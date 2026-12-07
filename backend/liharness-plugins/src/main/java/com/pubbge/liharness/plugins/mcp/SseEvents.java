package com.pubbge.liharness.plugins.mcp;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 逐个读取 text/event-stream 中的事件。只处理 event 和 data 两个字段，id、retry 与注释行忽略；
 * 多行 data 按规范用换行拼接。
 */
final class SseEvents {

    /** 一个 SSE 事件。没写 event 字段时名字是 message。 */
    record Event(String name, String data) {
    }

    /** 返回 false 表示不再需要后续事件，读取到此为止。 */
    @FunctionalInterface
    interface Handler {
        boolean accept(Event event) throws IOException;
    }

    private SseEvents() {
    }

    /** 读到流结束或 handler 返回 false 为止。 */
    static void read(InputStream in, Handler handler) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String name = null;
        StringBuilder data = null;
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                if (data != null && !handler.accept(new Event(name == null ? "message" : name, data.toString()))) {
                    return;
                }
                name = null;
                data = null;
                continue;
            }
            if (line.startsWith(":")) {
                continue;
            }
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String value = colon < 0 ? "" : line.substring(colon + 1);
            if (value.startsWith(" ")) {
                value = value.substring(1);
            }
            if (field.equals("event")) {
                name = value;
            } else if (field.equals("data")) {
                data = data == null ? new StringBuilder(value) : data.append('\n').append(value);
            }
        }
        if (data != null) {
            handler.accept(new Event(name == null ? "message" : name, data.toString()));
        }
    }
}
