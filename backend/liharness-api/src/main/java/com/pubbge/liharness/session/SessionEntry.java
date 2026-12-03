package com.pubbge.liharness.session;

import java.time.Instant;

/**
 * 会话日志中的一条记录：事件加上它在日志里的位置。
 *
 * @param sequence 在会话内从 1 开始连续递增
 * @param agent    产生这条事件的 Agent 名；用户消息为 null
 */
public record SessionEntry(String sessionId, long sequence, Instant at, String agent, SessionEvent event) {
}
