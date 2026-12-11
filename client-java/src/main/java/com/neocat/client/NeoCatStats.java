package com.neocat.client;

import java.util.Objects;

/**
 * SDK 运行期自观测只读快照（通过 {@link NeoCat#stats()} 获取）。
 *
 * <p>内部计数基于无锁 {@code LongAdder}，调用方读取快照对业务线程零锁竞争；
 * 错误摘要已脱敏，不包含共享令牌或业务报文内容。
 */
public final class NeoCatStats {

    private static final NeoCatStats EMPTY = new NeoCatStats(
            0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0, "", 0L);

    private final long offeredTrees;

    private final long droppedQueueFull;

    private final long droppedTreeOverflow;

    private final long abandonedTrees;

    private final long sentBatches;

    private final long sentTrees;

    private final long sendFailures;

    private final long rejectedBatches;

    private final long serverDroppedTrees;

    private final int queueSize;

    private final String lastErrorSummary;

    private final long lastSuccessEpochMs;

    NeoCatStats(long offeredTrees, long droppedQueueFull, long droppedTreeOverflow,
                long abandonedTrees, long sentBatches, long sentTrees,
                long sendFailures, long rejectedBatches, long serverDroppedTrees,
                int queueSize, String lastErrorSummary, long lastSuccessEpochMs) {
        this.offeredTrees = offeredTrees;
        this.droppedQueueFull = droppedQueueFull;
        this.droppedTreeOverflow = droppedTreeOverflow;
        this.abandonedTrees = abandonedTrees;
        this.sentBatches = sentBatches;
        this.sentTrees = sentTrees;
        this.sendFailures = sendFailures;
        this.rejectedBatches = rejectedBatches;
        this.serverDroppedTrees = serverDroppedTrees;
        this.queueSize = queueSize;
        this.lastErrorSummary = Objects.requireNonNullElse(lastErrorSummary, "");
        this.lastSuccessEpochMs = lastSuccessEpochMs;
    }

    static NeoCatStats empty() {
        return EMPTY;
    }

    public long getOfferedTrees() {
        return offeredTrees;
    }

    public long getDroppedQueueFull() {
        return droppedQueueFull;
    }

    public long getDroppedTreeOverflow() {
        return droppedTreeOverflow;
    }

    public long getAbandonedTrees() {
        return abandonedTrees;
    }

    public long getTotalDropped() {
        return droppedQueueFull + droppedTreeOverflow + abandonedTrees;
    }

    public long getSentBatches() {
        return sentBatches;
    }

    public long getSentTrees() {
        return sentTrees;
    }

    public long getSendFailures() {
        return sendFailures;
    }

    public long getRejectedBatches() {
        return rejectedBatches;
    }

    public long getServerDroppedTrees() {
        return serverDroppedTrees;
    }

    public int getQueueSize() {
        return queueSize;
    }

    public String getLastErrorSummary() {
        return lastErrorSummary;
    }

    public long getLastSuccessEpochMs() {
        return lastSuccessEpochMs;
    }

    @Override
    public String toString() {
        return "NeoCatStats{"
                + "offeredTrees=" + offeredTrees
                + ", droppedQueueFull=" + droppedQueueFull
                + ", droppedTreeOverflow=" + droppedTreeOverflow
                + ", abandonedTrees=" + abandonedTrees
                + ", sentBatches=" + sentBatches
                + ", sentTrees=" + sentTrees
                + ", sendFailures=" + sendFailures
                + ", rejectedBatches=" + rejectedBatches
                + ", serverDroppedTrees=" + serverDroppedTrees
                + ", queueSize=" + queueSize
                + ", lastErrorSummary='" + lastErrorSummary + '\''
                + ", lastSuccessEpochMs=" + lastSuccessEpochMs
                + '}';
    }
}
