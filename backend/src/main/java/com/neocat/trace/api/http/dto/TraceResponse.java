package com.neocat.trace.api.http.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Schema(name = "Trace", description = "按 traceId 组合多棵 MessageTree 形成的跨服务调用链")
@Getter
@AllArgsConstructor
public class TraceResponse {

    @Schema(description = "W3C 全链路 traceId（32 位小写十六进制）")
    private final String traceId;

    @Schema(description = "当按 messageId 反查 Trace 时，记录原始聚焦的 messageId", nullable = true)
    private final String focusMessageId;

    @Schema(description = "整条 Trace 是否已超过留存期")
    private final boolean expired;

    @Schema(description = "未收到上报的缺失下游子树数")
    private final long missingTrees;

    @Schema(description = "因超过留存期不可组装的过期下游子树数")
    private final long expiredTrees;

    @Schema(description = "是否触发了单次组装节点/树数上限截断保护")
    private final boolean truncated;

    @Schema(description = "组合后的顶层根节点列表（兼容外部网关多根扇出）")
    private final List<TraceNodeDto> roots;
}
