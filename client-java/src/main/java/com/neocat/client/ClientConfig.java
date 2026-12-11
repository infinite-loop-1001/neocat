package com.neocat.client;

import java.util.Objects;

import lombok.Builder;
import lombok.Getter;
import lombok.ToString;
import lombok.experimental.Accessors;

/**
 * SDK 运行参数（对应技术方案 04 §8.2 与技术方案 07 §1.2）。
 *
 * <p>不可变取值快照：初始化时创建，之后不再变化；需要换参数时重新 {@code NeoCat.init()}。
 * 只暴露采集期读取，不提供 setter，避免运行期并发读到半更新配置。
 *
 * <p>访问器保留原有的 {@code queueCapacity()} 形态（Lombok fluent），
 * 与 {@code ClientConfig.builder()} 一起构成已有 API 面。
 */
@Getter
@Accessors(fluent = true)
@ToString
public final class ClientConfig {

    /** 单棵活动树的默认节点上限。 */
    public static final int DEFAULT_MAX_NODES_PER_TREE = 2000;

    /** 单批发送的默认树数上限。 */
    public static final int DEFAULT_BATCH_SIZE = 100;

    /** 单批发送的协议树数硬上限（对齐服务端默认上限 200）。 */
    public static final int MAX_TREES_PER_BATCH = 200;

    /** 单批序列化字节数默认上限（768 KiB，预留服务端 1 MiB 缓冲）。 */
    public static final int DEFAULT_MAX_BATCH_BYTES = 768 * 1024;

    /** 启用 Gzip 压缩的默认负载阈值（64 KiB）。 */
    public static final int DEFAULT_GZIP_THRESHOLD_BYTES = 64 * 1024;

    /** 默认刷新间隔（毫秒）。 */
    public static final long DEFAULT_FLUSH_INTERVAL_MILLIS = 1000L;

    /** 默认单次 HTTP 超时（毫秒）。 */
    public static final long DEFAULT_SEND_TIMEOUT_MILLIS = 3000L;

    /** 本地待发送队列容量。满则丢弃，绝不阻塞业务（PRD 02 §8）。 */
    private final int queueCapacity;

    /** 单棵活动树的节点上限。超过时整树丢弃，防止未完成事务占用无界内存。 */
    private final int maxNodesPerTree;

    /** 单批发送的树数上限。 */
    private final int batchSize;

    /** 单批序列化字节数上限。 */
    private final int maxBatchBytes;

    /** 触发 Gzip 压缩的负载字节阈值。 */
    private final int gzipThresholdBytes;

    /** 定时刷新间隔（毫秒）。 */
    private final long flushIntervalMillis;

    /** 单次 HTTP 超时（毫秒）。 */
    private final long sendTimeoutMillis;

    /** 共享令牌（{@code X-NC-Token}）；平台未启用鉴权时为空。 */
    @ToString.Exclude
    private final String token;

    /** 上报端点，仅 {@code NeoCat.init(ClientConfig)} 使用；自备 {@link MessageSender} 时忽略。 */
    private final String endpoint;

    /** 服务唯一标识（协议 {@code service_name}）。 */
    private final String serviceName;

    /** 实例标识，通常为 IP（协议 {@code instance_id}）。 */
    private final String instanceId;

    /**
     * 只有 {@code queueCapacity} 必填；其余可选参数留空（0）时取默认值，
     * 与环境变量读取的「非法/非正数回退默认值」保持一致。
     */
    @Builder
    ClientConfig(int queueCapacity, int maxNodesPerTree, int batchSize,
                 int maxBatchBytes, int gzipThresholdBytes,
                 long flushIntervalMillis, long sendTimeoutMillis, String token,
                 String endpoint, String serviceName, String instanceId) {
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("queueCapacity 必须为正数，当前：" + queueCapacity);
        }
        this.queueCapacity = queueCapacity;
        this.maxNodesPerTree = positive(maxNodesPerTree, DEFAULT_MAX_NODES_PER_TREE);
        this.batchSize = positive(batchSize, DEFAULT_BATCH_SIZE);
        this.maxBatchBytes = positive(maxBatchBytes, DEFAULT_MAX_BATCH_BYTES);
        this.gzipThresholdBytes = positive(gzipThresholdBytes, DEFAULT_GZIP_THRESHOLD_BYTES);
        this.flushIntervalMillis = positive(flushIntervalMillis, DEFAULT_FLUSH_INTERVAL_MILLIS);
        this.sendTimeoutMillis = positive(sendTimeoutMillis, DEFAULT_SEND_TIMEOUT_MILLIS);
        this.token = Objects.requireNonNullElse(token, "");
        this.endpoint = Objects.requireNonNullElse(endpoint, "");
        this.serviceName = Objects.requireNonNullElse(serviceName, "");
        this.instanceId = Objects.requireNonNullElse(instanceId, "");
    }

    private static int positive(int value, int fallback) {
        return value < 1 ? fallback : value;
    }

    private static long positive(long value, long fallback) {
        return value < 1 ? fallback : value;
    }
}
