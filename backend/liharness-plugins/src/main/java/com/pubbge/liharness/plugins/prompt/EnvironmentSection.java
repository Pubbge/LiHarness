package com.pubbge.liharness.plugins.prompt;

import com.pubbge.liharness.prompt.PromptContext;
import com.pubbge.liharness.prompt.PromptSection;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Optional;

/** 当前日期、操作系统和工作区路径。精确到分钟，避免每秒都改变提示词前缀而影响缓存。 */
final class EnvironmentSection implements PromptSection {

    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final Clock clock;

    EnvironmentSection(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String name() {
        return "environment";
    }

    @Override
    public int order() {
        return 100;
    }

    @Override
    public Optional<String> render(PromptContext context) {
        ZonedDateTime now = ZonedDateTime.now(clock);
        return Optional.of("运行环境：\n- 当前时间：" + now.format(FORMAT) + " "
            + now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.CHINA) + "（" + now.getZone().getId() + "）\n"
            + "- 操作系统：" + System.getProperty("os.name") + "\n"
            + "- 工作区：" + context.workspace().toAbsolutePath());
    }
}
