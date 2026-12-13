package com.neocat.trace.api.http;

import java.time.Duration;

import com.neocat.common.error.ErrorCode;
import com.neocat.common.error.exception.ExpiredException;
import com.neocat.common.error.exception.ResourceNotFoundException;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.trace.api.http.convert.TraceConvert;
import com.neocat.trace.api.http.dto.MessageTreeResponse;
import com.neocat.trace.config.TraceConfig;
import com.neocat.trace.domain.tree.MessageTreeQueryService;
import com.neocat.trace.domain.tree.result.MessageTreeResult;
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
 * 单服务 MessageTree 接口（监控指标抽检入口，技术方案 14 §4.1）。
 *
 * <p>只返回当前服务单次请求的独立本地树，不拉取同链路其他服务树、不做跨服务合并。
 */
@Tag(name = "MessageTree", description = "按 messageId 查询单服务的独立本地 MessageTree")
@RestController
@DependsOn("traceConfig")
@RequestMapping("/api/message-trees")
public class MessageTreeController {

    private final MessageTreeQueryService queryService;

    private final TraceConvert convert;

    public MessageTreeController(MessageTreeQueryService queryService, TraceConvert convert) {
        this.queryService = queryService;
        this.convert = convert;
    }

    @Operation(operationId = "getMessageTree", summary = "查询单服务独立 MessageTree",
            description = "监控指标抽检入口专用：只返回当前服务本地调用树，不拉取跨服务子树；超期返回 410 TRACE_EXPIRED。")
    @ApiResponse(responseCode = "200", description = "单服务 MessageTree")
    @ApiResponse(responseCode = "404", description = "消息树不存在：TRACE_NOT_FOUND")
    @ApiResponse(responseCode = "410", description = "原始树超过留存期：TRACE_EXPIRED")
    @GetMapping("/{messageId}")
    public ResponseEntity<MessageTreeResponse> messageTree(
            @Parameter(description = "单棵本地 MessageTree ID", required = true) @PathVariable String messageId) {
        MessageTreeResult result = queryService.find(
                messageId, TimeProvider.now(), Duration.ofDays(TraceConfig.RETENTION_DAYS));

        if (result.isExpired()) {
            throw new ExpiredException(ErrorCode.TRACE_EXPIRED);
        }
        if (result.isMissing()) {
            throw new ResourceNotFoundException(ErrorCode.TRACE_NOT_FOUND);
        }

        return ResponseEntity.ok(convert.messageTreeResponse(result.getTree()));
    }
}
