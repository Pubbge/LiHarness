package com.pubbge.liharness.server.web;

import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.runtime.agent.RunningTurn;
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

    TurnController(Harness harness) {
        this.harness = harness;
    }

    /**
     * @return 202 和回合 id；输入为空返回 400，会话已有进行中的回合返回 409，Agent 缺少依赖返回 422
     */
    @PostMapping("/api/sessions/{sessionId}/turns")
    ResponseEntity<TurnStarted> start(@PathVariable String sessionId, @RequestBody StartTurn request) {
        if (request.input() == null || request.input().isBlank()) {
            throw new BadRequestException("请输入内容");
        }
        String agent = request.agent() == null || request.agent().isBlank() ? DEFAULT_AGENT : request.agent();
        RunningTurn turn = harness.turns().start(sessionId, agent, request.input().strip());
        return ResponseEntity.accepted().body(new TurnStarted(turn.turnId()));
    }

    /** 回合不存在或已结束时返回 404。 */
    @DeleteMapping("/api/turns/{turnId}")
    ResponseEntity<Void> cancel(@PathVariable String turnId) {
        return harness.turns().cancel(turnId) ? ResponseEntity.accepted().build() : ResponseEntity.notFound().build();
    }

    record StartTurn(String agent, String input) {
    }

    record TurnStarted(String turnId) {
    }
}
