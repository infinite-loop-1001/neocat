package com.neocat.trace.api.http.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Schema(name = "TraceNode", description = "跨服务组合调用树中的消息节点（下游 MessageTree 直接嵌于对应调用节点下）")
@Getter
@AllArgsConstructor
public class TraceNodeDto {

    @Schema(description = "节点唯一 ID（16 位小写十六进制）")
    private final String nodeId;

    @Schema(description = "同一 MessageTree 内的父节点 ID；树根为 null", nullable = true)
    private final String parentNodeId;

    @Schema(description = "所属本地 MessageTree 的 messageId")
    private final String messageId;

    @Schema(description = "所属服务名")
    private final String service;

    @Schema(description = "所属实例 ID", nullable = true)
    private final String instance;

    @Schema(description = "节点类型：TRANSACTION | EVENT | HEARTBEAT | METRIC")
    private final String kind;

    @Schema(description = "业务分类，如 URL / SQL / CALL / CACHE / business", nullable = true)
    private final String category;

    @Schema(description = "节点名，如 POST /orders")
    private final String name;

    @Schema(description = "状态：\"0\" 成功，其余值为失败")
    private final String status;

    @Schema(description = "事件时间（epoch millis）")
    private final long timestamp;

    @Schema(description = "耗时（毫秒）；仅 TRANSACTION 有意义")
    private final long durationMs;

    @Schema(description = "补充明细或异常堆栈")
    private final String detail;

    @Schema(description = "远程调用目标服务名；非远程调用为 null", nullable = true)
    private final String downstreamService;

    @Schema(description = "节点可用性：PRESENT | MISSING | EXPIRED")
    private final String availability;

    @Schema(description = "缺失或过期的原因说明；正常时为 null", nullable = true)
    private final String reason;

    @Schema(description = "是否为一棵独立 MessageTree 的根节点（跨服务边界标识）")
    private final boolean treeRoot;

    @Schema(description = "子节点列表（含本地子节点与移接挂入的下游 MessageTree 根节点）")
    private final List<TraceNodeDto> children;
}
