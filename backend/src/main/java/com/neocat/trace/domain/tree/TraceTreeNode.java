package com.neocat.trace.domain.tree;

import java.util.List;
import java.util.Objects;

import com.google.common.collect.Lists;
import org.springframework.modulith.NamedInterface;

/**
 * 组合后的跨服务调用树节点（Tree Merge 结果）。
 *
 * <p>单棵本地 {@code MessageTree} 保持完整边界元数据（{@code messageId}、{@code serviceName}、
 * {@code instanceId}、{@code treeRoot}）；跨服务组装时，下游整棵 {@code MessageTree} 的根节点
 * 直接移接（move/splice）到上游对应调用事务节点的 {@code children} 中。
 * {@code availability} 与 {@code missingReason} 区分 {@code MISSING}（未收到）与 {@code EXPIRED}（已过期）。
 */
@NamedInterface("trace")
public class TraceTreeNode {

    private final String nodeId;

    private final String parentNodeId;

    private final String messageId;

    private final String serviceName;

    private final String instanceId;

    private final String kind;

    private final String category;

    private final String name;

    private final String status;

    private final long timestamp;

    private final long durationMs;

    private final String detail;

    private final String downstreamService;

    private final NodeAvailability availability;

    private final String missingReason;

    private final boolean treeRoot;

    private final List<TraceTreeNode> children;

    public TraceTreeNode(String nodeId, String parentNodeId, String messageId, String serviceName,
                         String instanceId, String kind, String category, String name, String status,
                         long timestamp, long durationMs, String detail, String downstreamService,
                         NodeAvailability availability, String missingReason, boolean treeRoot) {
        this.nodeId = nodeId;
        this.parentNodeId = parentNodeId;
        this.messageId = messageId;
        this.serviceName = serviceName;
        this.instanceId = instanceId;
        this.kind = kind;
        this.category = category;
        this.name = name;
        this.status = status;
        this.timestamp = timestamp;
        this.durationMs = durationMs;
        this.detail = detail;
        this.downstreamService = downstreamService;
        this.availability = availability;
        this.missingReason = missingReason;
        this.treeRoot = treeRoot;
        this.children = Lists.newArrayList();
    }

    public String getNodeId() {
        return nodeId;
    }

    public String getParentNodeId() {
        return parentNodeId;
    }

    public String getMessageId() {
        return messageId;
    }

    public String getServiceName() {
        return serviceName;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public String getKind() {
        return kind;
    }

    public String getCategory() {
        return category;
    }

    public String getName() {
        return name;
    }

    public String getStatus() {
        return status;
    }

    public long getTimestamp() {
        return timestamp;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public String getDetail() {
        return detail;
    }

    public String getDownstreamService() {
        return downstreamService;
    }

    public NodeAvailability getAvailability() {
        return availability;
    }

    public String getMissingReason() {
        return missingReason;
    }

    public boolean isTreeRoot() {
        return treeRoot;
    }

    public List<TraceTreeNode> getChildren() {
        return children;
    }

    public String messageId() {
        return messageId;
    }

    public String serviceName() {
        return serviceName;
    }

    public String instanceId() {
        return instanceId;
    }

    public NodeAvailability availability() {
        return availability;
    }

    public String missingReason() {
        return missingReason;
    }

    public List<TraceTreeNode> children() {
        return children;
    }

    public void addChild(TraceTreeNode child) {
        children.add(child);
    }

    public boolean present() {
        return Objects.equals(availability, NodeAvailability.PRESENT);
    }

    public boolean hasCrossServiceChild() {
        for (TraceTreeNode child : children) {
            if (child.isTreeRoot() && !Objects.equals(child.getMessageId(), messageId)) {
                return true;
            }
        }
        return false;
    }

    /** 递归统计缺失占位子树数。 */
    public long countMissingTrees() {
        long self = treeRoot && Objects.equals(availability, NodeAvailability.MISSING) ? 1 : 0;
        long nested = 0;
        for (TraceTreeNode child : children) {
            nested += child.countMissingTrees();
        }
        return self + nested;
    }

    /** 递归统计过期占位子树数。 */
    public long countExpiredTrees() {
        long self = treeRoot && Objects.equals(availability, NodeAvailability.EXPIRED) ? 1 : 0;
        long nested = 0;
        for (TraceTreeNode child : children) {
            nested += child.countExpiredTrees();
        }
        return self + nested;
    }
}
