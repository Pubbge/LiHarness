package com.pubbge.liharness.plugins.time;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;

/** 返回当前时间。可选参数 timezone 为 IANA 时区名，缺省时使用本机时区。 */
final class CurrentTimeTool implements Tool {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Clock clock;

    CurrentTimeTool(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String name() {
        return "get_time";
    }

    @Override
    public String description() {
        return "获取当前日期和时间。用户问到现在几点、今天几号、星期几、时间间隔时使用。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{"timezone":{"type":"string","description":"IANA 时区名，例如 Asia/Singapore；不填则使用本机时区"}}}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        ZoneId zone;
        try {
            zone = arguments.optionalString("timezone").filter(z -> !z.isBlank()).map(ZoneId::of).orElse(clock.getZone());
        } catch (DateTimeException e) {
            return ToolResult.error("无法识别的时区：" + arguments.optionalString("timezone").orElse("") + "，请使用 IANA 时区名，例如 Asia/Shanghai");
        }
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(zone));
        return ToolResult.ok(now.format(FORMAT) + " " + now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.CHINA)
            + "（" + zone.getId() + "）");
    }
}
