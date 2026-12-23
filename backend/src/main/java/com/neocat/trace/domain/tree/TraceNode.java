package com.neocat.trace.domain.tree;

import java.util.Map;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.springframework.modulith.NamedInterface;

/**
 * 树内节点（用于 Trace 展示）。
 *
 * <p>nodeId 在树内唯一；parentNodeId 仅指向同一 MessageTree 内的父节点。
 * timestamp 是节点创建时间（epoch millis），durationMs 是包含子调用的总耗时。
 * kind 为协议节点类型名（TRANSACTION / EVENT / …），status 为 "0" 时成功。
 * detail 与 tags 保留附加展示信息，downstreamService 用于定位远程调用目标。
 */
@NamedInterface("trace")
@Getter
@EqualsAndHashCode
@ToString
public class TraceNode {
    private final String nodeId;

    private final String kind;

    private final String category;

    private final String name;

    private final String status;

    private final long timestamp;

    private final long durationMs;

    private final String detail;

    private final Map<String, String> tags;

    private final String parentNodeId;

    private final String downstreamService;

    /** Problem 异常聚合键。旧树没有该字段时为 null，取样退化为节点 Name。 */
    private final String exceptionName;

    public TraceNode(String nodeId, String kind, String category, String name, String status, long timestamp, long durationMs, String detail, Map<String, String> tags) {
        this(nodeId, kind, category, name, status, timestamp, durationMs, detail, tags, null, null, null);
    }

    public TraceNode(String nodeId, String kind, String category, String name, String status, long timestamp,
                     long durationMs, String detail, Map<String, String> tags, String parentNodeId, String downstreamService) {
        this(nodeId, kind, category, name, status, timestamp, durationMs, detail, tags, parentNodeId, downstreamService, null);
    }

    @Default
    public TraceNode(String nodeId, String kind, String category, String name, String status, long timestamp,
                     long durationMs, String detail, Map<String, String> tags, String parentNodeId,
                     String downstreamService, String exceptionName) {
        this.nodeId = nodeId;
        this.kind = kind;
        this.category = category;
        this.name = name;
        this.status = status;
        this.timestamp = timestamp;
        this.durationMs = durationMs;
        this.detail = detail;
        this.tags = tags;
        this.parentNodeId = parentNodeId;
        this.downstreamService = downstreamService;
        this.exceptionName = exceptionName;
    }

    /**
     * 仅供 MapStruct 选择完整构造器，旧的无层级构造器继续兼容历史调用方。
     */
    private @interface Default {
    }

}
