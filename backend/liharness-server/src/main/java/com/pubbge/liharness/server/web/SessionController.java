package com.pubbge.liharness.server.web;

import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEvent;
import com.pubbge.liharness.session.SessionSummary;
import java.time.Instant;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 会话接口。前端打开一个会话时订阅 {@code /events}：先收到全部历史记录，之后是新记录和实时进度。
 */
@RestController
@RequestMapping("/api/sessions")
class SessionController {

    private final Harness harness;
    private final SessionEventStreams streams;

    SessionController(Harness harness, SessionEventStreams streams) {
        this.harness = harness;
        this.streams = streams;
    }

    @GetMapping
    List<SessionView> list() {
        return harness.sessions().list().stream().map(this::view).toList();
    }

    @PostMapping
    SessionView create() {
        Session session = harness.sessions().create();
        return new SessionView(session.info().id(), "新对话", session.info().createdAt(), session.info().createdAt(), false);
    }

    /** 删除全部会话；正在回答的会话保留。 */
    @DeleteMapping
    ResponseEntity<Void> deleteAll() {
        for (SessionSummary summary : harness.sessions().list()) {
            if (harness.turns().activeIn(summary.id()).isEmpty()) {
                harness.sessions().delete(summary.id());
            }
        }
        return ResponseEntity.noContent().build();
    }

    /** 正在回答的会话不能删除，返回 409。 */
    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable String id) {
        if (harness.turns().activeIn(id).isPresent()) {
            throw new IllegalStateException("这个会话正在回答，请先停止");
        }
        harness.sessions().delete(id);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/{id}")
    SessionView rename(@PathVariable String id, @RequestBody Rename request) {
        String title = request.title() == null ? "" : request.title().strip();
        if (title.isEmpty()) {
            throw new IllegalArgumentException("标题不能为空");
        }
        session(id).append(new SessionEvent.Renamed(title), null);
        return harness.sessions().list().stream().filter(s -> s.id().equals(id)).findFirst().map(this::view).orElseThrow();
    }

    /** 清空对话：之前的内容不再发给模型，也不再显示；记忆、待办和审批信任一并清空。 */
    @PostMapping("/{id}/clear")
    ResponseEntity<Void> clear(@PathVariable String id) {
        if (harness.turns().activeIn(id).isPresent()) {
            throw new IllegalStateException("这个会话正在回答，请先停止");
        }
        session(id).append(new SessionEvent.HistoryCleared(), null);
        return ResponseEntity.noContent().build();
    }

    /**
     * SSE：{@code entry} 是会话记录，{@code live} 是实时进度。
     *
     * @param after 只推送序号大于它的记录，断线重连时传最后收到的序号
     */
    @GetMapping("/{id}/events")
    SseEmitter events(@PathVariable String id, @RequestParam(defaultValue = "0") long after) {
        return streams.open(id, after);
    }

    private Session session(String id) {
        return harness.sessions().find(id).orElseThrow(() -> new IllegalArgumentException("没有 id 为 " + id + " 的会话"));
    }

    private SessionView view(SessionSummary summary) {
        return new SessionView(summary.id(), summary.title(), summary.createdAt(), summary.updatedAt(),
            harness.turns().activeIn(summary.id()).isPresent());
    }

    record SessionView(String id, String title, Instant createdAt, Instant updatedAt, boolean running) {
    }

    record Rename(String title) {
    }
}
