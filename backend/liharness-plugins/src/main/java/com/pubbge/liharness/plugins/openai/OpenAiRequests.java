package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;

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
        return body.toString();
    }

    private static void addMessage(ArrayNode messages, Message message) {
        ObjectNode node = messages.addObject();
        switch (message.role()) {
            case USER -> node.put("role", "user").put("content", message.text());
            case ASSISTANT -> node.put("role", "assistant").put("content", message.text());
        }
    }
}
