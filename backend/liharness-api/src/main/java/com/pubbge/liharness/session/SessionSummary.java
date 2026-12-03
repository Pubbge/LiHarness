package com.pubbge.liharness.session;

import java.time.Instant;

/**
 * 会话列表中的一项。
 *
 * @param title 用户改过的标题，否则取第一条用户消息的开头
 */
public record SessionSummary(String id, String title, Instant createdAt, Instant updatedAt) {
}
