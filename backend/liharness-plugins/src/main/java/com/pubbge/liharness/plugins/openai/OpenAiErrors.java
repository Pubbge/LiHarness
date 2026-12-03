package com.pubbge.liharness.plugins.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pubbge.liharness.llm.ChatException;

/** 把 HTTP 错误响应转成 {@link ChatException}，消息里保留服务端给出的原因。 */
final class OpenAiErrors {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private OpenAiErrors() {
    }

    static ChatException fromResponse(int status, String body) {
        String detail = detail(body);
        if (status == 401 || status == 403) {
            return new ChatException(ChatException.Kind.AUTHENTICATION, "API Key 无效或没有权限（HTTP " + status + "）" + detail);
        }
        if (status == 429) {
            return new ChatException(ChatException.Kind.RATE_LIMITED, "请求太频繁或额度不足（HTTP 429）" + detail);
        }
        if (status >= 500) {
            return new ChatException(ChatException.Kind.SERVER, "模型服务出错（HTTP " + status + "）" + detail);
        }
        return new ChatException(ChatException.Kind.BAD_REQUEST, "请求被模型服务拒绝（HTTP " + status + "）" + detail);
    }

    private static String detail(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode node = MAPPER.readTree(body);
            String message = node.path("error").path("message").asText(node.path("message").asText(""));
            if (!message.isEmpty()) {
                return "：" + message;
            }
        } catch (Exception e) {
            // 不是 JSON，直接截取原文
        }
        String text = body.strip();
        return "：" + (text.length() > 200 ? text.substring(0, 200) + "…" : text);
    }
}
