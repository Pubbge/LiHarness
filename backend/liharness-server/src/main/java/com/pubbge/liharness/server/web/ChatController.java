package com.pubbge.liharness.server.web;

import com.pubbge.liharness.server.llm.ChatResponse;
import com.pubbge.liharness.server.llm.Message;
import com.pubbge.liharness.server.llm.TokenUsage;
import com.pubbge.liharness.server.openai.OpenAiChatModel;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 把前端传来的整段对话发给模型，返回模型的回答。后端不保存对话。 */
@RestController
class ChatController {

    private final OpenAiChatModel model;

    ChatController(OpenAiChatModel model) {
        this.model = model;
    }

    /**
     * @return 模型的回答；对话为空或最后一条不是用户消息返回 400，模型调用失败返回 502
     */
    @PostMapping("/api/chat")
    Reply chat(@RequestBody Conversation request) {
        List<Line> lines = request.messages() == null ? List.of() : request.messages();
        if (lines.isEmpty() || !"user".equals(lines.get(lines.size() - 1).role())) {
            throw new BadRequestException("对话的最后一条必须是用户消息");
        }
        List<Message> messages = new ArrayList<>(lines.size());
        for (Line line : lines) {
            messages.add(switch (line.role() == null ? "" : line.role()) {
                case "user" -> Message.user(line.text());
                case "assistant" -> Message.assistant(line.text());
                default -> throw new BadRequestException("未知的角色：" + line.role());
            });
        }
        ChatResponse response = model.call(messages);
        return new Reply(response.text(), response.usage());
    }

    /** 一条消息，role 为 user 或 assistant。 */
    record Line(String role, String text) {
    }

    record Conversation(List<Line> messages) {
    }

    record Reply(String text, TokenUsage usage) {
    }
}
