package com.pubbge.liharness.llm;

import java.util.Optional;
import java.util.function.Consumer;

/**
 * 一次模型调用的响应流，按到达顺序逐个拉取片段。
 *
 * <p>非线程安全，只能由一个线程消费。用完必须关闭；调用方的取消令牌被取消时，
 * 阻塞中的 {@link #next()} 会抛出 {@link com.pubbge.liharness.cancel.CancelledException}。
 */
public interface ChatStream extends AutoCloseable {

    /**
     * 下一个片段；流结束时返回 empty。正常结束的流，最后一个片段总是 {@link ChatChunk.Finished}。
     *
     * @throws ChatException 调用失败
     */
    Optional<ChatChunk> next();

    @Override
    void close();

    /** 读完整个流并拼装成完整回复，每个片段先交给 listener。返回前关闭流。 */
    default ChatResponse collect(Consumer<? super ChatChunk> listener) {
        try (this) {
            ResponseAccumulator accumulator = new ResponseAccumulator();
            Optional<ChatChunk> chunk;
            while ((chunk = next()).isPresent()) {
                listener.accept(chunk.get());
                accumulator.add(chunk.get());
            }
            return accumulator.toResponse();
        }
    }
}
