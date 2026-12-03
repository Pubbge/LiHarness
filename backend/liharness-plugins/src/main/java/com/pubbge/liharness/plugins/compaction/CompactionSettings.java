package com.pubbge.liharness.plugins.compaction;

/**
 * compaction 插件的配置。
 *
 * @param threshold  会话的模型消息超过这个数时触发压缩
 * @param keepRecent 压缩时原样保留的最近消息数（至少）
 */
public record CompactionSettings(Integer threshold, Integer keepRecent) {

    static final int THRESHOLD = 16;
    static final int KEEP_RECENT = 6;

    public CompactionSettings {
        threshold = threshold == null || threshold <= 0 ? THRESHOLD : threshold;
        keepRecent = keepRecent == null || keepRecent <= 0 ? KEEP_RECENT : keepRecent;
    }
}
