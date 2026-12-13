package com.neocat.trace.domain.tree;

import java.util.List;
import java.util.Objects;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.springframework.modulith.NamedInterface;

/**
 * 一棵独立的本地 MessageTree（含 W3C Trace 关联与树内节点）。
 *
 * <ul>
 *   <li>{@code traceId}：W3C 32 位小写 hex，跨服务 Trace 聚合主键；</li>
 *   <li>{@code messageId}：单棵本地树的全局唯一幂等键；</li>
 *   <li>{@code rootMessageId}：可选，NeoCat 入口树 ID（与 {@code traceId} 严格分开）；</li>
 *   <li>{@code callerNodeId}：W3C 16 位小写 hex，触发本次调用的上游 Transaction {@code nodeId}；</li>
 *   <li>{@code nodes}：本服务内部的全部消息节点（TRANSACTION / EVENT / HEARTBEAT / METRIC）。</li>
 * </ul>
 */
@NamedInterface("trace")
@Getter
@EqualsAndHashCode
@ToString
public class TraceTree {

    private final String traceId;

    private final String messageId;

    private final String rootMessageId;

    private final String parentMessageId;

    private final String callerNodeId;

    private final String serviceName;

    private final String instanceId;

    private final long treeTimestamp;

    private final String fingerprint;

    private final List<TraceNode> nodes;

    public TraceTree(String messageId, String rootMessageId, String parentMessageId, String serviceName,
                     String instanceId, long treeTimestamp, String fingerprint, List<TraceNode> nodes) {
        this(Objects.nonNull(rootMessageId) && !rootMessageId.isBlank() ? rootMessageId : messageId,
                messageId, rootMessageId, parentMessageId, "",
                serviceName, instanceId, treeTimestamp, fingerprint, nodes);
    }

    @Default
    public TraceTree(String traceId, String messageId, String rootMessageId, String parentMessageId,
                     String callerNodeId, String serviceName, String instanceId,
                     long treeTimestamp, String fingerprint, List<TraceNode> nodes) {
        this.traceId = Objects.isNull(traceId) ? "" : traceId;
        this.messageId = messageId;
        this.rootMessageId = Objects.isNull(rootMessageId) ? "" : rootMessageId;
        this.parentMessageId = Objects.isNull(parentMessageId) ? "" : parentMessageId;
        this.callerNodeId = Objects.isNull(callerNodeId) ? "" : callerNodeId;
        this.serviceName = serviceName;
        this.instanceId = instanceId;
        this.treeTimestamp = treeTimestamp;
        this.fingerprint = fingerprint;
        this.nodes = nodes;
    }

    public String effectiveTraceId() {
        if (Objects.nonNull(traceId) && !traceId.isBlank()) {
            return traceId;
        }
        if (Objects.nonNull(rootMessageId) && !rootMessageId.isBlank()) {
            return rootMessageId;
        }
        return messageId;
    }

    public boolean hasCaller() {
        return Objects.nonNull(callerNodeId) && !callerNodeId.isBlank();
    }

    public boolean hasParent() {
        return hasCaller() || (Objects.nonNull(parentMessageId) && !parentMessageId.isBlank());
    }

    /**
     * 仅供 MapStruct 选择完整构造器。
     */
    private @interface Default {
    }
}
