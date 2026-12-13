package com.neocat.trace.domain.tree;

import java.util.Objects;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.springframework.modulith.NamedInterface;

/**
 * Trace 关系记录（技术方案 06 §6、14 §3.2）。
 *
 * <p>关系索引与原始树分开存储：原始树有 7 天 TTL，关系记录用于在树被清理后
 * 仍然知道「这个 messageId / callerNodeId 曾经存在、属于哪条 traceId、归属哪个服务」。
 * 这正是区分 {@link NodeAvailability#MISSING}（从未收到）
 * 与 {@link NodeAvailability#EXPIRED}（曾收到但已过期）的依据。
 */
@NamedInterface("trace")
@Getter
@EqualsAndHashCode
@ToString
public class TraceRelation {

    private final String traceId;

    private final String messageId;

    private final String rootMessageId;

    private final String parentMessageId;

    private final String callerNodeId;

    private final String serviceName;

    private final String instanceId;

    private final long treeTimestamp;

    public TraceRelation(String messageId, String rootMessageId, String parentMessageId,
                         String serviceName, String instanceId, long treeTimestamp) {
        this(Objects.nonNull(rootMessageId) && !rootMessageId.isBlank() ? rootMessageId : messageId,
                messageId, rootMessageId, parentMessageId, "", serviceName, instanceId, treeTimestamp);
    }

    public TraceRelation(String traceId, String messageId, String rootMessageId, String parentMessageId,
                         String callerNodeId, String serviceName, String instanceId, long treeTimestamp) {
        this.traceId = Objects.isNull(traceId) ? "" : traceId;
        this.messageId = messageId;
        this.rootMessageId = Objects.isNull(rootMessageId) ? "" : rootMessageId;
        this.parentMessageId = Objects.isNull(parentMessageId) ? "" : parentMessageId;
        this.callerNodeId = Objects.isNull(callerNodeId) ? "" : callerNodeId;
        this.serviceName = serviceName;
        this.instanceId = instanceId;
        this.treeTimestamp = treeTimestamp;
    }

    public boolean hasCaller() {
        return Objects.nonNull(callerNodeId) && !callerNodeId.isBlank();
    }

    public boolean hasParent() {
        return hasCaller() || (Objects.nonNull(parentMessageId) && !parentMessageId.isBlank());
    }
}
