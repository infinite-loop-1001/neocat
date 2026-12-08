package com.neocat.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.neocat.protocol.ingest.v1.IngestRequest;
import com.neocat.protocol.ingest.v1.MessageTree;

/**
 * 完整消息树的有界缓冲与批量发送，不负责 TraceContext 的创建或生命周期。
 */
final class NeoCatClient {

    private final String serviceName;

    private final String instanceId;

    private final MessageSender sender;

    private final ClientConfig config;

    private final ArrayBlockingQueue<MessageTree> buffer;

    private final AtomicLong dropped;

    private final AtomicInteger sentBatches;

    private final AtomicInteger inFlight;

    private final AtomicBoolean shutdown;

    private final Thread flusher;

    NeoCatClient(ClientConfig config, String serviceName, String instanceId, MessageSender sender) {
        this.config = config;
        this.serviceName = serviceName;
        this.instanceId = instanceId;
        this.sender = sender;
        this.dropped = new AtomicLong();
        this.sentBatches = new AtomicInteger();
        this.inFlight = new AtomicInteger();
        this.shutdown = new AtomicBoolean(false);
        this.buffer = new ArrayBlockingQueue<>(Math.max(1, config.queueCapacity()));
        this.flusher = new Thread(this::run, "neocat-flush");
        this.flusher.setDaemon(true);
        this.flusher.start();
    }

    boolean enabled() {
        return !shutdown.get();
    }

    String serviceName() {
        return serviceName;
    }

    String instanceId() {
        return instanceId;
    }

    int maxNodesPerTree() {
        return Math.max(1, config.maxNodesPerTree());
    }

    long dropped() {
        return dropped.get();
    }

    int sentBatches() {
        return sentBatches.get();
    }

    boolean awaitFlush(long timeoutMillis) {
        long deadline = System.currentTimeMillis() + Math.max(0, timeoutMillis);
        while (System.currentTimeMillis() < deadline) {
            if (buffer.isEmpty() && inFlight.get() == 0) {
                try {
                    Thread.sleep(Math.min(20L, Math.max(1L, config.flushIntervalMillis())));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                if (buffer.isEmpty() && inFlight.get() == 0) {
                    return true;
                }
            }
            try {
                Thread.sleep(5L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return buffer.isEmpty() && inFlight.get() == 0;
    }

    void shutdown() {
        shutdown(Math.max(1L, config.sendTimeoutMillis()));
    }

    void shutdown(long timeoutMillis) {
        if (!shutdown.compareAndSet(false, true)) {
            return;
        }
        flusher.interrupt();
        try {
            if (timeoutMillis > 0) {
                flusher.join(timeoutMillis);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    void recordDrop() {
        dropped.incrementAndGet();
    }

    void offer(MessageTree tree) {
        if (shutdown.get() || Objects.isNull(tree)) {
            return;
        }
        if (!buffer.offer(tree)) {
            dropped.incrementAndGet();
        }
    }

    private void run() {
        while (!shutdown.get()) {
            try {
                flushOnce();
                Thread.sleep(Math.max(1L, config.flushIntervalMillis()));
            } catch (InterruptedException e) {
                // 清除中断后再做最后发送；HTTP 客户端不能带着 interrupt 标志 flush。
                break;
            } catch (Throwable ignored) {
                // 后台线程永不因异常退出。
            }
        }
        try {
            flushRemaining();
        } catch (Throwable ignored) {
            // 停机尽力发送。
        }
    }

    private void flushOnce() {
        int batchSize = Math.max(1, config.batchSize());
        inFlight.incrementAndGet();
        try {
            List<MessageTree> batch = new ArrayList<>(batchSize);
            buffer.drainTo(batch, batchSize);
            if (!batch.isEmpty()) {
                deliver(batch);
            }
        } finally {
            inFlight.decrementAndGet();
        }
    }

    private void flushRemaining() {
        inFlight.incrementAndGet();
        try {
            List<MessageTree> remaining = new ArrayList<>();
            buffer.drainTo(remaining);
            if (!remaining.isEmpty()) {
                deliver(remaining);
            }
        } finally {
            inFlight.decrementAndGet();
        }
    }

    private void deliver(List<MessageTree> batch) {
        if (batch.isEmpty()) {
            return;
        }
        try {
            IngestRequest request = IngestRequest.newBuilder()
                    .setProtocolVersion("1.0")
                    .addAllTrees(batch)
                    .build();
            sender.send(request.toByteArray());
            sentBatches.incrementAndGet();
        } catch (Throwable ignored) {
            // 发送失败不传播到业务线程。
        }
    }

}
