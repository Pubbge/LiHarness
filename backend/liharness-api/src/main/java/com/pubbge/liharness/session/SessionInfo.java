package com.pubbge.liharness.session;

import java.time.Instant;

/**
 * 会话的元信息。
 *
 * @param parentId 子会话的父会话；顶层会话为 null
 */
public record SessionInfo(String id, String parentId, Instant createdAt) {
}
