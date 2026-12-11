package com.neocat.ingest.api.http

import com.neocat.StaticConfigFixture
import com.neocat.common.error.ErrorCode
import com.neocat.ingest.config.IngestConfig
import com.neocat.ingest.domain.receive.IngestBatch
import com.neocat.ingest.domain.receive.IngestService
import com.neocat.ingest.domain.receive.result.IngestResult
import com.neocat.ingest.domain.receive.result.IngestStatus
import com.neocat.protocol.ingest.v1.IngestRequest
import com.neocat.protocol.ingest.v1.IngestResponse
import com.neocat.protocol.ingest.v1.Kind
import com.neocat.protocol.ingest.v1.MessageTree
import com.neocat.protocol.ingest.v1.Node
import com.neocat.protocol.ingest.v1.Status
import org.springframework.http.HttpHeaders
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import spock.lang.Specification

import java.lang.reflect.Field
import java.util.zip.GZIPOutputStream

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post

/**
 * 上报 HTTP 端点安全与压缩契约：
 * - X-NC-Token 常量时间鉴权（AUTH_TOKEN 非空时强制，空白时内网放行）
 * - Content-Encoding: gzip 流式限长解压与 Gzip Bomb 防护（上限 IngestConfig.MAX_BATCH_BYTES）
 */
class IngestControllerSpec extends Specification {

    private static final String PROTOBUF = "application/x-protobuf"

    Map<Field, Object> configSnapshot
    IngestService ingestService
    MockMvc mvc

    def setup() {
        configSnapshot = StaticConfigFixture.snapshot()
        StaticConfigFixture.defaults()
        ingestService = Mock(IngestService)
        mvc = MockMvcBuilders.standaloneSetup(new IngestController(ingestService)).build()
    }

    def cleanup() {
        StaticConfigFixture.restore(configSnapshot)
    }

    private static byte[] samplePayload() {
        IngestRequest.newBuilder()
                .setProtocolVersion("1.0")
                .addTrees(MessageTree.newBuilder()
                        .setServiceName("order")
                        .setInstanceId("10.0.0.8")
                        .setMessageId("order-1")
                        .setRootMessageId("order-1")
                        .setTreeTimestamp(1_700_000_000_000L)
                        .addNodes(Node.newBuilder()
                                .setNodeId("n1")
                                .setKind(Kind.EVENT)
                                .setCategory("business")
                                .setName("created")
                                .setStatus("0")
                                .setTimestamp(1_700_000_000_000L)))
                .build()
                .toByteArray()
    }

    private static byte[] gzip(byte[] raw) {
        def out = new ByteArrayOutputStream()
        new GZIPOutputStream(out).withCloseable { it.write(raw) }
        return out.toByteArray()
    }

    private static IngestResult acceptedResult() {
        return new IngestResult(IngestStatus.ACCEPTED, "OK", 1, 0, 0, 0)
    }

    // ── X-NC-Token 鉴权 ──────────────────────────────────────

    def "AUTH_TOKEN 为空白时允许不带令牌上报"() {
        given:
        IngestConfig.AUTH_TOKEN = "   "
        byte[] payload = samplePayload()

        when:
        def response = mvc.perform(post("/api/v1/ingest")
                .contentType(PROTOBUF)
                .content(payload))
                .andReturn().response

        then:
        1 * ingestService.accept(_ as IngestBatch, payload.length) >> acceptedResult()
        response.status == 202
        IngestResponse.parseFrom(response.contentAsByteArray).status == Status.ACCEPTED
    }

    def "AUTH_TOKEN 非空时令牌匹配才放行"() {
        given:
        IngestConfig.AUTH_TOKEN = "prod-secret-token"
        byte[] payload = samplePayload()

        when:
        def response = mvc.perform(post("/api/v1/ingest")
                .contentType(PROTOBUF)
                .header("X-NC-Token", "prod-secret-token")
                .content(payload))
                .andReturn().response

        then:
        1 * ingestService.accept(_ as IngestBatch, payload.length) >> acceptedResult()
        response.status == 202
        IngestResponse.parseFrom(response.contentAsByteArray).status == Status.ACCEPTED
    }

    def "AUTH_TOKEN 非空时缺失或错误令牌返回 401 且不进入业务处理"() {
        given:
        IngestConfig.AUTH_TOKEN = "prod-secret-token"
        def request = post("/api/v1/ingest").contentType(PROTOBUF).content(samplePayload())
        if (presented != null) {
            request.header("X-NC-Token", presented)
        }

        when:
        def response = mvc.perform(request).andReturn().response

        then:
        0 * ingestService.accept(_, _)
        response.status == 401
        def parsed = IngestResponse.parseFrom(response.contentAsByteArray)
        parsed.status == Status.REJECTED
        parsed.code == Integer.toString(ErrorCode.UNAUTHENTICATED.code())

        where:
        presented << [null, "", "   ", "wrong-token", "prod-secret-token-extra"]
    }

    // ── Content-Encoding: gzip ───────────────────────────────

    def "Content-Encoding 为 gzip 时解压后按解压字节数交给 IngestService"() {
        given:
        IngestConfig.AUTH_TOKEN = ""
        byte[] raw = samplePayload()
        byte[] compressed = gzip(raw)

        when:
        def response = mvc.perform(post("/api/v1/ingest")
                .contentType(PROTOBUF)
                .header(HttpHeaders.CONTENT_ENCODING, "GZIP")
                .content(compressed))
                .andReturn().response

        then:
        1 * ingestService.accept({ IngestBatch batch ->
            batch.protocolVersion == "1.0" && batch.trees.size() == 1 && batch.trees[0].serviceName == "order"
        }, raw.length) >> acceptedResult()
        response.status == 202
        IngestResponse.parseFrom(response.contentAsByteArray).status == Status.ACCEPTED
    }

    def "Gzip 解压后超过 MAX_BATCH_BYTES 时立即拒绝并返回 400 BATCH_TOO_LARGE"() {
        given: "构造高压缩比数据：压缩后不足 1 KiB，解压后 64 KiB，而上限设为 4 KiB"
        IngestConfig.AUTH_TOKEN = ""
        IngestConfig.MAX_BATCH_BYTES = 4096
        byte[] bomb = gzip(new byte[64 * 1024])
        assert bomb.length < 1024

        when:
        def response = mvc.perform(post("/api/v1/ingest")
                .contentType(PROTOBUF)
                .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                .content(bomb))
                .andReturn().response

        then:
        0 * ingestService.accept(_, _)
        response.status == 400
        def parsed = IngestResponse.parseFrom(response.contentAsByteArray)
        parsed.status == Status.REJECTED
        parsed.code == Integer.toString(ErrorCode.BATCH_TOO_LARGE.code())
    }

    def "损坏的 Gzip 流返回 400 MALFORMED_TREE"() {
        given:
        IngestConfig.AUTH_TOKEN = ""

        when:
        def response = mvc.perform(post("/api/v1/ingest")
                .contentType(PROTOBUF)
                .header(HttpHeaders.CONTENT_ENCODING, "gzip")
                .content([1, 2, 3, 4] as byte[]))
                .andReturn().response

        then:
        0 * ingestService.accept(_, _)
        response.status == 400
        def parsed = IngestResponse.parseFrom(response.contentAsByteArray)
        parsed.status == Status.REJECTED
        parsed.code == Integer.toString(ErrorCode.MALFORMED_TREE.code())
    }

    def "不支持的 Content-Encoding 返回 400 MALFORMED_TREE"() {
        given:
        IngestConfig.AUTH_TOKEN = ""

        when:
        def response = mvc.perform(post("/api/v1/ingest")
                .contentType(PROTOBUF)
                .header(HttpHeaders.CONTENT_ENCODING, "br")
                .content(samplePayload()))
                .andReturn().response

        then:
        0 * ingestService.accept(_, _)
        response.status == 400
        def parsed = IngestResponse.parseFrom(response.contentAsByteArray)
        parsed.status == Status.REJECTED
        parsed.code == Integer.toString(ErrorCode.MALFORMED_TREE.code())
    }

    def "Content-Encoding 为 identity 时按明文正常处理"() {
        given:
        IngestConfig.AUTH_TOKEN = ""
        byte[] raw = samplePayload()

        when:
        def response = mvc.perform(post("/api/v1/ingest")
                .contentType(PROTOBUF)
                .header(HttpHeaders.CONTENT_ENCODING, "identity")
                .content(raw))
                .andReturn().response

        then:
        1 * ingestService.accept(_ as IngestBatch, raw.length) >> acceptedResult()
        response.status == 202
    }
}
