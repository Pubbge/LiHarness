package com.pubbge.liharness.server.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pubbge.liharness.server.llm.Message;
import java.util.List;

/** 生成 Chat Completions 的请求体。 */
final class OpenAiRequests {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpenAiRequests() {
    }

    static String body(String model, List<Message> messages) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", model);
        body.put("stream", true);
        body.putObject("stream_options").put("include_usage", true);
        ArrayNode array = body.putArray("messages");
        for (Message message : messages) {
            String role = switch (message.role()) {
                case USER -> "user";
                case ASSISTANT -> "assistant";
            };
            array.addObject().put("role", role).put("content", message.text());
        }
        return body.toString();
    }
}
