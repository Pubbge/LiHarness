package com.pubbge.liharness.plugins.memory;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.util.Map;

/** 读写会话的跨轮记忆。写入和删除的效果由调用历史保存，见 {@link MemoryState}。 */
final class MemoryTool implements Tool {

    static final String NAME = "memory";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "跨轮记忆。用户说出值得记住的稳定事实时用 write 保存；command：write 保存、read 读取、keys 列出、delete 删除。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "command":{"type":"string","enum":["write","read","keys","delete"],"description":"记忆操作"},
              "key":{"type":"string","description":"记忆的键"},
              "value":{"type":"string","description":"write 时要保存的值"}},
             "required":["command"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        Map<String, String> facts = MemoryState.of(context.session());
        String command = arguments.string("command");
        String key = arguments.optionalString("key").orElse("").strip();
        return switch (command) {
            case "write" -> {
                String value = arguments.optionalString("value").orElse("").strip();
                if (key.isEmpty() || value.isEmpty()) {
                    yield ToolResult.error("write 需要非空的 key 和 value");
                }
                yield ToolResult.ok("已保存 " + key + "（当前记忆 " + (facts.containsKey(key) ? facts.size() : facts.size() + 1) + " 项）");
            }
            case "read" -> facts.containsKey(key) ? ToolResult.ok(key + " = " + facts.get(key))
                : ToolResult.ok(key + " 不存在。当前记忆的键：" + facts.keySet());
            case "keys" -> ToolResult.ok(facts.isEmpty() ? "记忆为空" : "记忆：" + facts);
            case "delete" -> facts.containsKey(key) ? ToolResult.ok("已删除 " + key) : ToolResult.error(key + " 不存在");
            default -> ToolResult.error("未知的 command：" + command + "，可用 write、read、keys、delete");
        };
    }
}
