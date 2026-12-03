package com.pubbge.liharness.server.web;

import com.pubbge.liharness.kernel.Registration;
import com.pubbge.liharness.runtime.Harness;
import com.pubbge.liharness.session.LiveEntry;
import com.pubbge.liharness.session.Session;
import com.pubbge.liharness.session.SessionEntry;
import java.io.IOException;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 把某个会话的新记录（{@code entry}）和实时进度（{@code live}）推给 SSE 连接。
 *
 * <p>事件监听器运行在追加记录的线程上，并且持有会话的锁，所以它只把事件放进队列；所有发送都在调度线程上
 * 串行执行，不会与会话的锁互相等待。连接建立时先订阅，再在调度线程上补发序号大于 after 的历史记录，
 * 补发完成之前队列只积累不发送；按序号去重，保证不丢不重。每 15 秒发送一次注释行作为心跳。
 */
@Component
class SessionEventStreams {

    private static final long HEARTBEAT_SECONDS = 15;

    private final Harness harness;
    private final ScheduledExecutorService scheduler;

    SessionEventStreams(Harness harness, ScheduledExecutorService scheduler) {
        this.harness = harness;
        this.scheduler = scheduler;
    }

    /**
     * @throws IllegalArgumentException 会话不存在
     */
    SseEmitter open(String sessionId, long afterSequence) {
        Session session = harness.sessions().find(sessionId)
            .orElseThrow(() -> new IllegalArgumentException("没有 id 为 " + sessionId + " 的会话"));
        Stream stream = new Stream(afterSequence);
        stream.entries = harness.events().subscribe(SessionEntry.class, entry -> {
            if (entry.sessionId().equals(sessionId)) {
                stream.enqueue(entry);
            }
        });
        stream.live = harness.events().subscribe(LiveEntry.class, entry -> {
            if (entry.sessionId().equals(sessionId)) {
                stream.enqueue(entry);
            }
        });
        stream.emitter.onCompletion(stream::close);
        stream.emitter.onTimeout(stream::close);
        stream.emitter.onError(error -> stream.close());
        scheduler.execute(() -> stream.start(session.entries()));
        stream.heartbeat = scheduler.scheduleWithFixedDelay(stream::heartbeat, HEARTBEAT_SECONDS, HEARTBEAT_SECONDS,
            TimeUnit.SECONDS);
        return stream.emitter;
    }

    /** 一条 SSE 连接。除 enqueue 外的方法都只在调度线程上调用。 */
    private final class Stream {

        final SseEmitter emitter = new SseEmitter(0L);
        final Queue<Object> queue = new ConcurrentLinkedQueue<>();
        Registration entries;
        Registration live;
        ScheduledFuture<?> heartbeat;
        private long lastSequence;
        private volatile boolean ready;
        private volatile boolean closed;

        Stream(long afterSequence) {
            this.lastSequence = afterSequence;
        }

        /** 任意线程调用：只入队，发送交给调度线程。 */
        void enqueue(Object event) {
            queue.add(event);
            if (ready) {
                scheduler.execute(this::drain);
            }
        }

        void start(Iterable<SessionEntry> backlog) {
            backlog.forEach(this::sendEntry);
            ready = true;
            drain();
        }

        void drain() {
            Object event;
            while (!closed && (event = queue.poll()) != null) {
                if (event instanceof SessionEntry entry) {
                    sendEntry(entry);
                } else if (event instanceof LiveEntry entry) {
                    send("live", EntryView.Live.of(entry));
                }
            }
        }

        void heartbeat() {
            if (closed) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().comment("ping"));
            } catch (IOException | IllegalStateException e) {
                close();
            }
        }

        private void sendEntry(SessionEntry entry) {
            if (entry.sequence() > lastSequence) {
                lastSequence = entry.sequence();
                send("entry", EntryView.of(entry));
            }
        }

        private void send(String name, Object data) {
            if (closed) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(name).data(data, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                close();
            }
        }

        synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (entries != null) {
                entries.close();
            }
            if (live != null) {
                live.close();
            }
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
            queue.clear();
            try {
                emitter.complete();
            } catch (IllegalStateException e) {
                // 连接已经结束
            }
        }
    }
}
