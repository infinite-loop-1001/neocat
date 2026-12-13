package com.neocat.trace.api.http.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Schema(name = "MessageNode", description = "单棵 MessageTree 内的消息节点（TRANSACTION / EVENT / HEARTBEAT / METRIC）")
@Getter
@AllArgsConstructor
public class MessageNodeDto {

    @Schema(description = "树内唯一节点 ID（16 位小写十六进制）")
    private final String nodeId;

    @Schema(description = "同一 MessageTree 内的父节点 ID；根节点为 null", nullable = true)
    private final String parentNodeId;

    @Schema(description = "节点类型：TRANSACTION | EVENT | HEARTBEAT | METRIC")
    private final String kind;

    @Schema(description = "业务分类，如 URL / SQL / CALL / CACHE / business", nullable = true)
    private final String category;

    @Schema(description = "节点名，如 POST /orders")
    private final String name;

    @Schema(description = "状态：\"0\" 成功，其余值为失败")
    private final String status;

    @Schema(description = "耗时（毫秒）；仅 TRANSACTION 有意义")
    private final long durationMs;

    @Schema(description = "补充明细或异常堆栈")
    private final String detail;

    @Schema(description = "事件时间（epoch millis）")
    private final long timestamp;

    @Schema(description = "远程调用目标服务名；非远程调用为 null", nullable = true)
    private final String downstreamService;
}
