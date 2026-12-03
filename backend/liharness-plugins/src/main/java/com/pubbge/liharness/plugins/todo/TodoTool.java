package com.pubbge.liharness.plugins.todo;

import com.pubbge.liharness.tool.Tool;
import com.pubbge.liharness.tool.ToolArguments;
import com.pubbge.liharness.tool.ToolContext;
import com.pubbge.liharness.tool.ToolResult;
import java.util.OptionalInt;

/** 维护当前任务的计划清单。 */
final class TodoTool implements Tool {

    static final String NAME = "todo";

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return "维护当前任务的计划清单。多步任务开始时用 action=add 逐条拆解步骤，每完成一步用 action=complete 勾掉；"
            + "清单对用户实时可见。";
    }

    @Override
    public String parameters() {
        return """
            {"type":"object","properties":{
              "action":{"type":"string","enum":["add","complete","list"],"description":"add 添加、complete 完成、list 查看"},
              "item":{"type":"string","description":"add 时为待办内容；complete 时为序号或关键词"}},
             "required":["action"]}""";
    }

    @Override
    public ToolResult invoke(ToolArguments arguments, ToolContext context) {
        TodoList list = TodoList.of(context.session());
        String item = arguments.optionalString("item").orElse("").strip();
        return switch (arguments.string("action")) {
            case "add" -> {
                if (item.isEmpty()) {
                    yield ToolResult.error("add 需要非空的 item");
                }
                list.add(item);
                yield ToolResult.ok("已添加待办 " + list.items().size() + "：" + item);
            }
            case "complete" -> {
                OptionalInt index = list.complete(item);
                yield index.isPresent() ? ToolResult.ok("已完成：" + list.items().get(index.getAsInt()).text())
                    : ToolResult.error("没有找到待办：" + item + "\n" + list.render());
            }
            case "list" -> ToolResult.ok(list.render());
            default -> ToolResult.error("未知的 action，可用 add、complete、list");
        };
    }
}
