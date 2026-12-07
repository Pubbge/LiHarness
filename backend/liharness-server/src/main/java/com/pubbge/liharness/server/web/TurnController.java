package com.pubbge.liharness.server.web;

import com.pubbge.liharness.llm.Attachment;
import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.agent.RunningTurn;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 发起和停止回合。回合的过程通过会话的事件流推送，这里只返回回合 id。 */
@RestController
class TurnController {

    static final String DEFAULT_AGENT = "default";

    private final Harness harness;
    private final AttachmentStore attachments;

    TurnController(Harness harness, AttachmentStore attachments) {
        this.harness = harness;
        this.attachments = attachments;
    }

    /**
     * 可以只发附件不写文字。
     *
     * @return 202 和回合 id；输入和附件都为空、附件不存在返回 400，会话已有进行中的回合返回 409，Agent 缺少依赖返回 422
     */
    @PostMapping("/api/sessions/{sessionId}/turns")
    ResponseEntity<TurnStarted> start(@PathVariable String sessionId, @RequestBody StartTurn request) {
        List<Attachment> files = new ArrayList<>();
        for (String id : request.attachments() == null ? List.<String>of() : request.attachments()) {
            files.add(attachments.find(id).orElseThrow(() -> new BadRequestException("附件已经不存在，请重新上传")));
        }
        String input = request.input() == null ? "" : request.input().strip();
        if (input.isEmpty() && files.isEmpty()) {
            throw new BadRequestException("请输入内容");
        }
        String agent = request.agent() == null || request.agent().isBlank() ? DEFAULT_AGENT : request.agent();
        RunningTurn turn = harness.turns().start(sessionId, agent, input, files);
        return ResponseEntity.accepted().body(new TurnStarted(turn.turnId()));
    }

    /** 回合不存在或已结束时返回 404。 */
    @DeleteMapping("/api/turns/{turnId}")
    ResponseEntity<Void> cancel(@PathVariable String turnId) {
        return harness.turns().cancel(turnId) ? ResponseEntity.accepted().build() : ResponseEntity.notFound().build();
    }

    /**
     * @param attachments 已上传附件的 id，可以为空
     */
    record StartTurn(String agent, String input, List<String> attachments) {
    }

    record TurnStarted(String turnId) {
    }
}
