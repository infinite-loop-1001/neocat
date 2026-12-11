package com.neocat.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;
import java.util.logging.Logger;

import com.google.protobuf.CodedOutputStream;
import com.neocat.protocol.ingest.v1.IngestRequest;
import com.neocat.protocol.ingest.v1.MessageTree;
import com.neocat.protocol.ingest.v1.Status;

/**
 * 完整消息树的有界缓冲与批量发送，不负责 TraceContext 的创建或生命周期。
 *
 * <p>采用「队列达批量阈值立即唤醒 + 定时兜底」双触发机制，并在发送与停机阶段统一按
 * 「树数上限 + 序列化字节上限」双维度切批，避免触发服务端 {@code 400 BATCH_TOO_LARGE}。
 */
final class NeoCatClient {

    static final long DEFAULT_ERROR_LOG_INTERVAL_MILLIS = 60_000L;

    private static final String PROTOCOL_VERSION = "1.0";

    private static final int PROTOCOL_HEADER_BYTES =
            CodedOutputStream.computeStringSize(IngestRequest.PROTOCOL_VERSION_FIELD_NUMBER, PROTOCOL_VERSION);

    private static final int MAX_SUMMARY_LENGTH = 200;

    private static final Logger LOGGER = Logger.getLogger(NeoCatClient.class.getName());

    private final String serviceName;

    private final String instanceId;

    private final MessageSender sender;

    private final ClientConfig config;

    private final int batchLimit;

    private final int maxBatchBytes;

    private final long flushIntervalMillis;

    private final long errorLogIntervalNanos;

    private final ArrayBlockingQueue<MessageTree> buffer;

    private final LongAdder offeredTrees;

    private final LongAdder droppedQueueFull;

    private final LongAdder droppedTreeOverflow;

    private final LongAdder abandonedTrees;

    private final LongAdder sentBatches;

    private final LongAdder sentTrees;

    private final LongAdder sendFailures;

    private final LongAdder rejectedBatches;

    private final LongAdder serverDroppedTrees;

    private final AtomicInteger inFlight;

    private final AtomicBoolean wakeSignaled;

    private final AtomicBoolean shutdown;

    private final Thread flusher;

    private volatile String lastErrorSummary;

    private volatile long lastSuccessEpochMs;

    private long lastErrorLogNanos;

    private long consecutiveFailures;

    private long suppressedErrors;

    NeoCatClient(ClientConfig config, String serviceName, String instanceId, MessageSender sender) {
        this(config, serviceName, instanceId, sender, DEFAULT_ERROR_LOG_INTERVAL_MILLIS);
    }

    NeoCatClient(ClientConfig config, String serviceName, String instanceId,
                 MessageSender sender, long errorLogIntervalMillis) {
        this.config = config;
        this.serviceName = serviceName;
        this.instanceId = instanceId;
        this.sender = sender;
        this.batchLimit = Math.max(1, Math.min(config.batchSize(), ClientConfig.MAX_TREES_PER_BATCH));
        this.maxBatchBytes = Math.max(1, config.maxBatchBytes());
        this.flushIntervalMillis = Math.max(1L, config.flushIntervalMillis());
        this.errorLogIntervalNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(1L, errorLogIntervalMillis));
        this.buffer = new ArrayBlockingQueue<>(Math.max(1, config.queueCapacity()));
        this.offeredTrees = new LongAdder();
        this.droppedQueueFull = new LongAdder();
        this.droppedTreeOverflow = new LongAdder();
        this.abandonedTrees = new LongAdder();
        this.sentBatches = new LongAdder();
        this.sentTrees = new LongAdder();
        this.sendFailures = new LongAdder();
        this.rejectedBatches = new LongAdder();
        this.serverDroppedTrees = new LongAdder();
        this.inFlight = new AtomicInteger();
        this.wakeSignaled = new AtomicBoolean(false);
        this.shutdown = new AtomicBoolean(false);
        this.lastErrorSummary = "";
        this.lastSuccessEpochMs = 0L;
        this.lastErrorLogNanos = 0L;
        this.consecutiveFailures = 0L;
        this.suppressedErrors = 0L;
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
        return droppedQueueFull.sum() + droppedTreeOverflow.sum() + abandonedTrees.sum();
    }

    int sentBatches() {
        long value = sentBatches.sum();
        return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) value;
    }

    NeoCatStats stats() {
        return new NeoCatStats(
                offeredTrees.sum(),
                droppedQueueFull.sum(),
                droppedTreeOverflow.sum(),
                abandonedTrees.sum(),
                sentBatches.sum(),
                sentTrees.sum(),
                sendFailures.sum(),
                rejectedBatches.sum(),
                serverDroppedTrees.sum(),
                buffer.size(),
                lastErrorSummary,
                lastSuccessEpochMs);
    }

    boolean awaitFlush(long timeoutMillis) {
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMillis);
        while (System.currentTimeMillis() < deadline) {
            if (buffer.isEmpty() && inFlight.get() == 0) {
                try {
                    Thread.sleep(Math.min(20L, flushIntervalMillis));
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
        LockSupport.unpark(flusher);
        try {
            if (timeoutMillis > 0L) {
                flusher.join(timeoutMillis);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    void recordTreeOverflow() {
        droppedTreeOverflow.increment();
    }

    void recordAbandoned() {
        abandonedTrees.increment();
    }

    void offer(MessageTree tree) {
        if (shutdown.get() || Objects.isNull(tree)) {
            return;
        }
        if (!buffer.offer(tree)) {
            droppedQueueFull.increment();
            return;
        }
        offeredTrees.increment();
        if (buffer.size() >= batchLimit && wakeSignaled.compareAndSet(false, true)) {
            LockSupport.unpark(flusher);
        }
    }

    private void run() {
        while (!shutdown.get()) {
            try {
                if (buffer.size() < batchLimit) {
                    wakeSignaled.set(false);
                    if (buffer.size() < batchLimit && !shutdown.get()) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(flushIntervalMillis));
                    }
                }
                if (Thread.interrupted() && shutdown.get()) {
                    break;
                }
                if (shutdown.get()) {
                    break;
                }
                drainAndDeliverAll();
            } catch (Throwable ignored) {
                // 后台线程永不因异常退出。
            }
        }
        // 清除中断标志后再做停机发送；HTTP 客户端不能带着 interrupt 标志 flush。
        Thread.interrupted();
        try {
            drainAndDeliverAll();
        } catch (Throwable ignored) {
            // 停机尽力发送。
        }
    }

    private void drainAndDeliverAll() {
        inFlight.incrementAndGet();
        try {
            List<MessageTree> batch = new ArrayList<>();
            int batchBytes = PROTOCOL_HEADER_BYTES;
            MessageTree tree;
            while (Objects.nonNull(tree = buffer.poll())) {
                int entryBytes = CodedOutputStream.computeMessageSize(IngestRequest.TREES_FIELD_NUMBER, tree);
                if (PROTOCOL_HEADER_BYTES + entryBytes > maxBatchBytes) {
                    droppedTreeOverflow.increment();
                    String summary = "单棵消息树超过批次字节上限：" + (PROTOCOL_HEADER_BYTES + entryBytes)
                            + " > " + maxBatchBytes;
                    lastErrorSummary = summary;
                    logRateLimitedWarn(summary);
                    continue;
                }
                if (!batch.isEmpty()
                        && (batch.size() >= batchLimit || batchBytes + entryBytes > maxBatchBytes)) {
                    deliver(batch);
                    batch = new ArrayList<>();
                    batchBytes = PROTOCOL_HEADER_BYTES;
                }
                batch.add(tree);
                batchBytes += entryBytes;
            }
            if (!batch.isEmpty()) {
                deliver(batch);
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
                    .setProtocolVersion(PROTOCOL_VERSION)
                    .addAllTrees(batch)
                    .build();
            byte[] payload = request.toByteArray();
            if (sender instanceof DetailedMessageSender detailed) {
                SendResult result = detailed.sendDetailed(payload);
                onSendSuccess(batch.size(), result);
            } else {
                sender.send(payload);
                onSendSuccess(batch.size(), null);
            }
        } catch (Throwable error) {
            onSendFailure(error);
        }
    }

    private void onSendSuccess(int treeCount, SendResult result) {
        sentBatches.increment();
        sentTrees.add(treeCount);
        lastSuccessEpochMs = System.currentTimeMillis();
        if (consecutiveFailures > 0L) {
            LOGGER.info("NeoCat 上报已恢复正常（此前连续失败 " + consecutiveFailures + " 批）");
            consecutiveFailures = 0L;
            suppressedErrors = 0L;
        }
        if (Objects.isNull(result)) {
            return;
        }
        if (result.getDroppedTrees() > 0) {
            serverDroppedTrees.add(result.getDroppedTrees());
            String summary = "服务端队列满丢弃 " + result.getDroppedTrees() + " 棵树 (code=" + result.getCode() + ")";
            lastErrorSummary = summary;
            logRateLimitedWarn(summary);
        }
        if (Objects.equals(result.getStatus(), Status.REJECTED)) {
            rejectedBatches.increment();
            String summary = "服务端拒绝批次 (HTTP " + result.getHttpStatus() + ", code=" + result.getCode() + ")";
            lastErrorSummary = summary;
            logRateLimitedWarn(summary);
        }
    }

    private void onSendFailure(Throwable error) {
        sendFailures.increment();
        if (error instanceof IngestSendException) {
            rejectedBatches.increment();
        }
        consecutiveFailures++;
        String summary = summarize(error);
        lastErrorSummary = summary;
        logRateLimitedWarn(summary);
    }

    private void logRateLimitedWarn(String summary) {
        long now = System.nanoTime();
        if (lastErrorLogNanos == 0L || now - lastErrorLogNanos >= errorLogIntervalNanos) {
            long skipped = suppressedErrors;
            suppressedErrors = 0L;
            lastErrorLogNanos = now;
            String suffix = skipped > 0L ? "（窗口内已折叠 " + skipped + " 次同类告警）" : "";
            LOGGER.warning("NeoCat 上报异常：" + summary + "，当前本地队列=" + buffer.size() + suffix);
        } else {
            suppressedErrors++;
        }
    }

    private String summarize(Throwable error) {
        if (Objects.isNull(error)) {
            return "未知错误";
        }
        String text = error instanceof IngestSendException sendError
                ? sendError.getSummary()
                : error.getClass().getSimpleName()
                        + (Objects.isNull(error.getMessage()) || error.getMessage().isBlank()
                                ? "" : ": " + error.getMessage());
        text = text.replace('\r', ' ').replace('\n', ' ');
        String token = config.token();
        if (!token.isBlank()) {
            text = text.replace(token, "***");
        }
        return text.length() <= MAX_SUMMARY_LENGTH ? text : text.substring(0, MAX_SUMMARY_LENGTH) + "...";
    }
}
