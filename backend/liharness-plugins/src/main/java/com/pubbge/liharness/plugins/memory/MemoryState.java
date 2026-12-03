package com.pubbge.liharness.plugins.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.ToolCalls;
import java.util.LinkedHashMap;
import java.util.Map;

/** 重放会话中成功的 memory 调用，得到当前记忆。 */
final class MemoryState {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private MemoryState() {
    }

    static Map<String, String> of(Session session) {
        Map<String, String> facts = new LinkedHashMap<>();
        for (ToolCalls.Recorded recorded : ToolCalls.succeeded(session, MemoryTool.NAME)) {
            JsonNode args;
            try {
                args = MAPPER.readTree(recorded.call().arguments());
            } catch (Exception e) {
                continue;
            }
            String key = args.path("key").asText("");
            switch (args.path("command").asText("")) {
                case "write" -> facts.put(key, args.path("value").asText(""));
                case "delete" -> facts.remove(key);
                default -> {
                }
            }
        }
        return facts;
    }
}
