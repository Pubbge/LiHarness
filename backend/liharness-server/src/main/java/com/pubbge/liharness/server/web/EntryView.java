package com.pubbge.liharness.server.web;

import com.pubbge.liharness.session.LiveEntry;
import com.pubbge.liharness.session.SessionEntry;
import java.time.Instant;

/**
 * 会话记录的 JSON 形式。{@code type} 是事件的类型名（如 UserMessage），前端据此解释 {@code event} 的字段。
 */
record EntryView(String sessionId, long sequence, Instant at, String agent, String type, Object event) {

    static EntryView of(SessionEntry entry) {
        return new EntryView(entry.sessionId(), entry.sequence(), entry.at(), entry.agent(),
            entry.event().getClass().getSimpleName(), entry.event());
    }

    /** 实时进度的 JSON 形式，没有序号。 */
    record Live(String sessionId, String type, Object update) {

        static Live of(LiveEntry entry) {
            return new Live(entry.sessionId(), entry.update().getClass().getSimpleName(), entry.update());
        }
    }
}
