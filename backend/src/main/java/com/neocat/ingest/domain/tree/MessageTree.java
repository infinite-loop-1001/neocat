package com.neocat.ingest.domain.tree;

import java.util.List;
import java.util.Objects;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.springframework.modulith.NamedInterface;

/**
 * 一棵本地 MessageTree（PRD 02 §2、技术方案 04 §2、14 §3）。
 *
 * <p>关键 ID 语义：
 * <ul>
 *   <li>{@code traceId} W3C 32 位小写 hex，跨服务 Trace 聚合主键；</li>
 *   <li>{@code messageId} 全局唯一，是单棵树级幂等键；</li>
 *   <li>{@code parentMessageId} 可选：跨服务调用时的直接来源（上游）MessageTree ID；</li>
 *   <li>{@code callerNodeId} W3C 16 位小写 hex，触发本次调用的上游 Transaction {@code nodeId}；</li>
 *   <li>{@code treeTimestamp} 树内最早节点事件时间，用于迟到判定与 Trace 过期计算。</li>
 * </ul>
 */
@NamedInterface("tree")
@Getter
@EqualsAndHashCode
@ToString
public class MessageTree {

    private final String serviceName;

    private final String instanceId;

    private final String traceId;

    private final String messageId;

    private final String parentMessageId;

    private final String callerNodeId;

    private final long treeTimestamp;

    private final List<RawNode> nodes;

    public MessageTree(String serviceName, String instanceId, String traceId, String messageId,
                       String parentMessageId, String callerNodeId,
                       long treeTimestamp, List<RawNode> nodes) {
        this.serviceName = serviceName;
        this.instanceId = instanceId;
        this.traceId = traceId;
        this.messageId = messageId;
        this.parentMessageId = parentMessageId;
        this.callerNodeId = callerNodeId;
        this.treeTimestamp = treeTimestamp;
        this.nodes = nodes;
    }

    public boolean hasCaller() {
        return Objects.nonNull(callerNodeId) && !callerNodeId.isBlank();
    }

    public boolean hasParent() {
        return (Objects.nonNull(callerNodeId) && !callerNodeId.isBlank())
                || (Objects.nonNull(parentMessageId) && !parentMessageId.isBlank());
    }
}
