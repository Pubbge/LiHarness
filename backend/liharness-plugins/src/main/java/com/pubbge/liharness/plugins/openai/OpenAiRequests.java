package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;

/** 把 {@link ChatRequest} 转成 Chat Completions 的请求体。 */
final class OpenAiRequests {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpenAiRequests() {
    }

    static String body(String model, ChatRequest request, String reasoningEffort) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("model", model);
        body.put("stream", true);
        body.putObject("stream_options").put("include_usage", true);
        body.put("max_tokens", request.maxOutputTokens());
        if (reasoningEffort != null) {
            body.put("reasoning_effort", reasoningEffort);
        }
        ArrayNode messages = body.putArray("messages");
        if (!request.systemPrompt().isEmpty()) {
            messages.addObject().put("role", "system").put("content", request.systemPrompt());
        }
        request.messages().forEach(message -> addMessage(messages, message));
        if (!request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            request.tools().forEach(spec -> addTool(tools, spec));
        }
        return body.toString();
    }

    private static void addMessage(ArrayNode messages, Message message) {
        ObjectNode node = messages.addObject();
        switch (message.role()) {
            case USER -> node.put("role", "user").put("content", message.text());
            case TOOL -> node.put("role", "tool").put("tool_call_id", message.toolCallId()).put("content", message.text());
            case ASSISTANT -> {
                node.put("role", "assistant");
                if (message.text().isEmpty() && !message.toolCalls().isEmpty()) {
                    node.putNull("content");
                } else {
                    node.put("content", message.text());
                }
                if (!message.toolCalls().isEmpty()) {
                    ArrayNode calls = node.putArray("tool_calls");
                    for (ToolCall call : message.toolCalls()) {
                        ObjectNode item = calls.addObject().put("id", call.id()).put("type", "function");
                        item.putObject("function").put("name", call.name()).put("arguments", call.arguments());
                    }
                }
            }
        }
    }

    private static void addTool(ArrayNode tools, ToolSpec spec) {
        ObjectNode function = tools.addObject().put("type", "function").putObject("function");
        function.put("name", spec.name()).put("description", spec.description());
        try {
            function.set("parameters", MAPPER.readTree(spec.parameters()));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("工具 " + spec.name() + " 的参数 Schema 不是合法的 JSON", e);
        }
    }
}
