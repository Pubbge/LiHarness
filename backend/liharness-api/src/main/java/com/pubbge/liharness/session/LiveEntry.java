package com.pubbge.liharness.session;

/** 发布到事件总线上的一条实时进度。 */
public record LiveEntry(String sessionId, LiveUpdate update) {
}
