package com.neocat.trace.api.http.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Schema(name = "MessageTree", description = "单服务的独立本地 MessageTree（监控指标抽检入口）")
@Getter
@AllArgsConstructor
public class MessageTreeResponse {

    @Schema(description = "单棵本地树的全局唯一 ID")
    private final String messageId;

    @Schema(description = "所属 W3C 全链路 traceId（32 位小写十六进制）")
    private final String traceId;

    @Schema(description = "NeoCat 入口树 messageId；外部网关入口可为空", nullable = true)
    private final String rootMessageId;

    @Schema(description = "直接来源（上游）MessageTree ID；入口树或上游非 NeoCat 时为空", nullable = true)
    private final String parentMessageId;

    @Schema(description = "触发本次调用的上游事务节点 ID；入口树为空", nullable = true)
    private final String callerNodeId;

    @Schema(description = "所属服务名")
    private final String service;

    @Schema(description = "所属实例 ID")
    private final String instance;

    @Schema(description = "树内最早节点事件时间（epoch millis）")
    private final long treeTimestamp;

    @Schema(description = "原始树是否已超过留存期")
    private final boolean expired;

    @Schema(description = "本服务内部的消息节点列表")
    private final List<MessageNodeDto> nodes;
}
