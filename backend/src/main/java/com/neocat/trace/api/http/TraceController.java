package com.neocat.trace.api.http;

import java.time.Duration;

import com.neocat.common.error.ErrorCode;
import com.neocat.common.error.exception.ExpiredException;
import com.neocat.common.error.exception.ResourceNotFoundException;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.trace.api.http.convert.TraceConvert;
import com.neocat.trace.api.http.dto.TraceResponse;
import com.neocat.trace.config.TraceConfig;
import com.neocat.trace.domain.tree.TraceAssembler;
import com.neocat.trace.domain.tree.result.AssemblyResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.context.annotation.DependsOn;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 跨服务 Trace 接口（独立 Trace 入口，技术方案 14 §4.2）。
 *
 * <p>支持传入 W3C {@code traceId} 直接组合整条链路，也兼容传入 {@code messageId} 自动反查所属 {@code traceId}。
 * {@code MISSING} 与 {@code EXPIRED} 占位子树在对应调用事务节点下方分开表达。
 */
@Tag(name = "Trace", description = "按 traceId（或 messageId）组合多棵 MessageTree 形成跨服务调用链")
@RestController
@DependsOn("traceConfig")
@RequestMapping("/api/traces")
public class TraceController {

    private final TraceAssembler assembler;

    private final TraceConvert convert;

    public TraceController(TraceAssembler assembler, TraceConvert convert) {
        this.assembler = assembler;
        this.convert = convert;
    }

    @Operation(operationId = "getTrace", summary = "组合跨服务调用链 Trace",
            description = "按 traceId 组合同一链路的全部 MessageTree（支持传入 messageId 反查）；"
                    + "MISSING 与 EXPIRED 分开表达，超期返回 410 TRACE_EXPIRED。")
    @ApiResponse(responseCode = "200", description = "组合后的跨服务调用树，含缺失与过期子树计数")
    @ApiResponse(responseCode = "404", description = "Trace 不存在：TRACE_NOT_FOUND")
    @ApiResponse(responseCode = "410", description = "原始树超过留存期：TRACE_EXPIRED")
    @GetMapping("/{traceId}")
    public ResponseEntity<TraceResponse> trace(
            @Parameter(description = "W3C traceId 或任意服务的 messageId", required = true) @PathVariable String traceId) {
        AssemblyResult result = assembler.assemble(
                traceId, TimeProvider.now(), Duration.ofDays(TraceConfig.RETENTION_DAYS));

        if (result.isExpired()) {
            throw new ExpiredException(ErrorCode.TRACE_EXPIRED);
        }
        if (result.isMissing()) {
            throw new ResourceNotFoundException(ErrorCode.TRACE_NOT_FOUND);
        }

        return ResponseEntity.ok(convert.response(result));
    }
}
