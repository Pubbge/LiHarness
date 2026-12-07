package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.llm.ChatRequest;
import com.pubbge.liharness.llm.Message;
import com.pubbge.liharness.llm.ToolCall;
import com.pubbge.liharness.llm.ToolSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

/** 把 {@link ChatRequest} 转成 Chat Completions 的请求体。 */
final class OpenAiRequests {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpenAiRequests() {
    }

    /**
     * @param vision 模型能否看图。能看时用户消息的图片以 data URL 的形式放进 content 数组；
     *               不能看时只保留文字（附件的文件名和路径已经在文字里），并说明图片没有发送
     */
    static String body(String model, ChatRequest request, String reasoningEffort, boolean vision) {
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
        request.messages().forEach(message -> addMessage(messages, message, vision));
        if (!request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            request.tools().forEach(spec -> addTool(tools, spec));
        }
        return body.toString();
    }

    private static void addMessage(ArrayNode messages, Message message, boolean vision) {
        ObjectNode node = messages.addObject();
        switch (message.role()) {
            case USER -> addUser(node, message, vision);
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

    private static void addUser(ObjectNode node, Message message, boolean vision) {
        node.put("role", "user");
        if (message.images().isEmpty()) {
            node.put("content", message.text());
            return;
        }
        if (!vision) {
            node.put("content", message.text() + "\n\n（当前模型不支持看图，图片附件没有发送，只能看到它的文件名和路径）");
            return;
        }
        ArrayNode parts = node.putArray("content");
        if (!message.text().isEmpty()) {
            parts.addObject().put("type", "text").put("text", message.text());
        }
        for (Attachment image : message.images()) {
            try {
                String data = Base64.getEncoder().encodeToString(Files.readAllBytes(Path.of(image.path())));
                parts.addObject().put("type", "image_url").putObject("image_url")
                    .put("url", "data:" + image.mediaType() + ";base64," + data);
            } catch (IOException e) {
                parts.addObject().put("type", "text").put("text", "（图片 " + image.name() + " 读取失败：" + e.getMessage() + "）");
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
