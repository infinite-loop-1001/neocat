package com.neocat.ingest.api.http;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Objects;
import java.util.zip.GZIPInputStream;

import com.google.protobuf.InvalidProtocolBufferException;
import com.neocat.common.error.ErrorCode;
import com.neocat.common.error.NeocatException;
import com.neocat.ingest.api.http.convert.IngestConvert;
import com.neocat.ingest.api.http.dto.QueueStatsResponse;
import com.neocat.ingest.config.IngestConfig;
import com.neocat.ingest.domain.receive.IngestBatch;
import com.neocat.ingest.domain.receive.IngestService;
import com.neocat.ingest.domain.receive.result.IngestResult;
import com.neocat.ingest.infra.protocol.IngestRequestMapper;
import com.neocat.ingest.infra.protocol.IngestResponseMapper;
import com.neocat.protocol.ingest.v1.IngestRequest;
import com.neocat.protocol.ingest.v1.IngestResponse;
import com.neocat.protocol.ingest.v1.Status;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 上报接收接口（技术方案 04-ingest-protocol.md §1、§5）。
 *
 * <p>端点 {@code POST /api/v1/ingest}，请求与响应均为 Protobuf。
 *
 * <p>关键语义：**接收成功只表示平台接受了处理尝试，不表示报表已完成**；
 * 队列满时返回 202 + DROPPED，客户端视为成功且不重试（PRD 02 §8、§11）。
 */
@Tag(name = "上报接收", description = "Protobuf 上报接收与队列观测")
@RestController
@RequestMapping("/api/v1")
public class IngestController {

    private static final MediaType PROTOBUF = MediaType.parseMediaType("application/x-protobuf");

    private static final String TOKEN_HEADER = "X-NC-Token";

    private static final String GZIP = "gzip";

    private static final String IDENTITY = "identity";

    private static final int DECOMPRESS_BUFFER_SIZE = 8192;

    private final IngestService ingest;

    public IngestController(IngestService ingest) {
        this.ingest = ingest;
    }

    @Operation(operationId = "ingestBatch", summary = "接收一批上报数据（Protobuf）",
            description = "请求与响应都是 application/x-protobuf 二进制：报文体是 IngestRequest，"
                    + "响应体是 IngestResponse 生成的协议消息。接收成功只表示平台接受了处理尝试，"
                    + "不代表报表已完成；队列满返回 202 + DROPPED，客户端视为成功且不重试。"
                    + "当平台配置了 neocat.ingest.auth-token 时须通过 X-NC-Token 鉴权；"
                    + "支持 Content-Encoding: gzip 流式限长解压。")
    @ApiResponse(responseCode = "202", description = "ACCEPTED / DUPLICATE / DROPPED，响应体为 IngestResponse",
            content = @Content(mediaType = "application/x-protobuf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "400", description = "报文体无法解析或协议非法（MALFORMED_TREE / BATCH_TOO_LARGE 等）",
            content = @Content(mediaType = "application/x-protobuf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "401", description = "共享令牌缺失或无效（X-NC-Token）",
            content = @Content(mediaType = "application/x-protobuf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "409", description = "messageId 冲突：ID_CONFLICT",
            content = @Content(mediaType = "application/x-protobuf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "422", description = "树已过期：TREE_EXPIRED",
            content = @Content(mediaType = "application/x-protobuf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "500", description = "未预期错误，响应体同样为 IngestResponse",
            content = @Content(mediaType = "application/x-protobuf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "503", description = "平台初始化中：PLATFORM_INITIALIZING",
            content = @Content(mediaType = "application/x-protobuf", schema = @Schema(type = "string", format = "binary")))
    @PostMapping(value = "/ingest", consumes = "application/x-protobuf", produces = "application/x-protobuf")
    public ResponseEntity<byte[]> ingest(
            @Parameter(description = "共享上报令牌（平台配置 neocat.ingest.auth-token 非空时必填）")
            @RequestHeader(value = TOKEN_HEADER, required = false) String token,
            @Parameter(description = "内容编码，支持 gzip（解压上限受 neocat.ingest.max-batch-bytes 限制）")
            @RequestHeader(value = HttpHeaders.CONTENT_ENCODING, required = false) String contentEncoding,
            @RequestBody byte[] payload) {
        if (!isAuthorized(token)) {
            return rejected(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHENTICATED, "上报令牌缺失或无效");
        }
        try {
            byte[] decoded = decodeBody(payload, contentEncoding);
            IngestRequest request = IngestRequest.parseFrom(decoded);
            IngestBatch batch = IngestRequestMapper.toBatch(request);
            IngestResult result = ingest.accept(batch, decoded.length);
            return ResponseEntity.status(IngestResponseMapper.httpStatusOf(result))
                    .contentType(PROTOBUF)
                    .body(IngestResponseMapper.toResponse(result).toByteArray());
        } catch (BatchTooLargeException e) {
            return rejected(HttpStatus.BAD_REQUEST, ErrorCode.BATCH_TOO_LARGE, e.getMessage());
        } catch (MalformedEncodingException e) {
            return rejected(HttpStatus.BAD_REQUEST, ErrorCode.MALFORMED_TREE, e.getMessage());
        } catch (NeocatException e) {
            return ResponseEntity.status(IngestResponseMapper.httpStatusOf(e))
                    .contentType(PROTOBUF)
                    .body(IngestResponseMapper.fromError(e, 0).toByteArray());
        } catch (InvalidProtocolBufferException e) {
            // 仅反序列化失败是格式错误；其他未预期异常不能误报客户端错误
            return rejected(HttpStatus.BAD_REQUEST, ErrorCode.MALFORMED_TREE, "请求体无法解析为 IngestRequest");
        } catch (Exception e) {
            return rejected(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR,
                    ErrorCode.INTERNAL_ERROR.message());
        }
    }

    /** 队列观测：容量、水位与累计丢弃，用于容量诊断与降级决策。 */
    @Operation(operationId = "ingestQueueStats", summary = "查询上报队列水位",
            description = "返回队列容量、当前长度、累计丢弃数与水位比例，用于容量诊断与降级决策。")
    @ApiResponse(responseCode = "200", description = "队列观测数据")
    @GetMapping("/ingest/stats")
    public ResponseEntity<QueueStatsResponse> stats() {
        return ResponseEntity.ok(IngestConvert.stats(ingest.queueStats()));
    }

    private static boolean isAuthorized(String presented) {
        String expected = IngestConfig.AUTH_TOKEN;
        if (Objects.isNull(expected) || expected.isBlank()) {
            return true;
        }
        if (Objects.isNull(presented) || presented.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] decodeBody(byte[] payload, String contentEncoding) {
        if (Objects.isNull(contentEncoding) || contentEncoding.isBlank()) {
            return payload;
        }
        String normalized = contentEncoding.trim().toLowerCase(Locale.ROOT);
        if (Objects.equals(IDENTITY, normalized)) {
            return payload;
        }
        if (!Objects.equals(GZIP, normalized)) {
            throw new MalformedEncodingException("不支持的 Content-Encoding：" + contentEncoding.trim());
        }
        return gunzipBounded(payload, IngestConfig.MAX_BATCH_BYTES);
    }

    private static byte[] gunzipBounded(byte[] compressed, int maxBytes) {
        if (maxBytes < 1) {
            throw new BatchTooLargeException("解压后批次字节超过上限 " + maxBytes);
        }
        int initialCapacity = Math.min(Math.max(compressed.length, 256), Math.min(maxBytes, 65_536));
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream out = new ByteArrayOutputStream(initialCapacity)) {
            byte[] buffer = new byte[DECOMPRESS_BUFFER_SIZE];
            int total = 0;
            int read;
            while ((read = gzip.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new BatchTooLargeException("解压后批次字节超过上限 " + maxBytes);
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (BatchTooLargeException e) {
            throw e;
        } catch (IOException e) {
            throw new MalformedEncodingException("无法解压 Gzip 上报请求体");
        }
    }

    private static ResponseEntity<byte[]> rejected(HttpStatus httpStatus, ErrorCode errorCode, String message) {
        IngestResponse response = IngestResponse.newBuilder()
                .setStatus(Status.REJECTED)
                .setCode(Integer.toString(errorCode.code()))
                .setMessage(message)
                .build();
        return ResponseEntity.status(httpStatus).contentType(PROTOBUF).body(response.toByteArray());
    }

    private static final class BatchTooLargeException extends RuntimeException {

        private BatchTooLargeException(String message) {
            super(message);
        }
    }

    private static final class MalformedEncodingException extends RuntimeException {

        private MalformedEncodingException(String message) {
            super(message);
        }
    }
}
