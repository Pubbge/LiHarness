package com.pubbge.liharness.plugins.todo;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.ToolCalls;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/** 会话的待办清单，由成功的 todo 调用重放得到。 */
final class TodoList {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 一条待办。 */
    record Item(String text, boolean done) {
    }

    private final List<Item> items = new ArrayList<>();

    static TodoList of(Session session) {
        TodoList list = new TodoList();
        for (ToolCalls.Recorded recorded : ToolCalls.succeeded(session, TodoTool.NAME)) {
            try {
                JsonNode args = MAPPER.readTree(recorded.call().arguments());
                String item = args.path("item").asText("").strip();
                switch (args.path("action").asText("")) {
                    case "add" -> list.add(item);
                    case "complete" -> list.complete(item);
                    default -> {
                    }
                }
            } catch (Exception e) {
                // 参数无法解析的调用当时就失败了，不会出现在成功记录里；这里只是防御
            }
        }
        return list;
    }

    List<Item> items() {
        return List.copyOf(items);
    }

    void add(String text) {
        items.add(new Item(text, false));
    }

    /** 按序号（从 1 开始）或文字找到第一条未完成的待办并勾掉，返回它的位置。 */
    OptionalInt complete(String indexOrText) {
        OptionalInt index = find(indexOrText);
        index.ifPresent(i -> items.set(i, new Item(items.get(i).text(), true)));
        return index;
    }

    OptionalInt find(String indexOrText) {
        try {
            int index = Integer.parseInt(indexOrText.strip()) - 1;
            if (index >= 0 && index < items.size()) {
                return OptionalInt.of(index);
            }
        } catch (NumberFormatException e) {
            // 不是序号，按文字匹配
        }
        for (int i = 0; i < items.size(); i++) {
            if (!items.get(i).done() && items.get(i).text().contains(indexOrText.strip())) {
                return OptionalInt.of(i);
            }
        }
        return OptionalInt.empty();
    }

    String render() {
        if (items.isEmpty()) {
            return "当前没有待办";
        }
        StringBuilder out = new StringBuilder("当前计划：\n");
        for (int i = 0; i < items.size(); i++) {
            out.append(i + 1).append(". [").append(items.get(i).done() ? "x" : " ").append("] ").append(items.get(i).text()).append('\n');
        }
        return out.toString().strip();
    }
}
