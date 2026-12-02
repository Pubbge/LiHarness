package com.pubbge.liharness.plugins.mock;

import com.pubbge.liharness.cancel.CancellationToken;
import com.pubbge.liharness.cancel.CancelledException;
import com.pubbge.liharness.llm.ChatChunk;
import com.pubbge.liharness.llm.ChatStream;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;

/** 按固定间隔逐个吐出预先准备好的片段，模拟网络流式输出。 */
final class ScriptedStream implements ChatStream {

    private final Iterator<ChatChunk> chunks;
    private final CancellationToken cancel;
    private final long delayMillis;

    ScriptedStream(List<ChatChunk> chunks, CancellationToken cancel, long delayMillis) {
        this.chunks = List.copyOf(chunks).iterator();
        this.cancel = cancel;
        this.delayMillis = delayMillis;
    }

    @Override
    public Optional<ChatChunk> next() {
        cancel.throwIfCancelled();
        if (!chunks.hasNext()) {
            return Optional.empty();
        }
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancelledException();
        }
        cancel.throwIfCancelled();
        return Optional.of(chunks.next());
    }

    @Override
    public void close() {
    }
}
