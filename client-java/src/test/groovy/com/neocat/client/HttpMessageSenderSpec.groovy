package com.neocat.client

import com.neocat.protocol.ingest.v1.IngestResponse
import com.neocat.protocol.ingest.v1.Status
import com.sun.net.httpserver.HttpServer
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPInputStream


/**
 * 真实 HTTP 发送实现（技术设计 04 §1）：JDK HttpClient + Protobuf。
 *
 * <p>用回环端口上的 JDK HttpServer 当对端：不连任何中间件，只是把
 * 「我们到底发了什么」变成可断言的事实（方法、路径、头、字节）。
 */
class HttpMessageSenderSpec extends Specification {

    HttpServer server
    final List<Map> received = new CopyOnWriteArrayList<>()
    int status = 202
    byte[] responseBody = new byte[0]

    def setup() {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/ingest") { exchange ->
            received << [method  : exchange.requestMethod,
                         type    : exchange.requestHeaders.getFirst("Content-Type"),
                         encoding: exchange.requestHeaders.getFirst("Content-Encoding"),
                         token   : exchange.requestHeaders.getFirst("X-NC-Token"),
                         payload : exchange.requestBody.bytes]
            if (responseBody.length > 0) {
                exchange.responseHeaders.add("Content-Type", "application/x-protobuf")
                exchange.sendResponseHeaders(status, responseBody.length)
                exchange.responseBody.write(responseBody)
            } else {
                exchange.sendResponseHeaders(status, -1)
            }
            exchange.close()
        }
        server.start()
    }

    def cleanup() {
        server.stop(0)
    }

    private String endpoint() {
        return "http://127.0.0.1:${server.address.port}/api/v1/ingest"
    }

    def "发送使用 POST + Protobuf 且原样送出字节"() {
        given:
        def sender = new HttpMessageSender(endpoint(), "", 2000L)

        when:
        sender.send([1, 2, 3, 4, 5] as byte[])

        then:
        received.size() == 1
        received[0].method == "POST"
        received[0].type == "application/x-protobuf"
        received[0].encoding == null
        received[0].payload.toList() == [1, 2, 3, 4, 5]
    }

    def "令牌非空时携带 X-NC-Token"() {
        when:
        new HttpMessageSender(endpoint(), "dev-token", 2000L).send([1] as byte[])

        then:
        received[0].token == "dev-token"
    }

    def "令牌为空白时不发送该头"() {
        when:
        new HttpMessageSender(endpoint(), "  ", 2000L).send([1] as byte[])

        then:
        received[0].token == null
    }

    def "按 ClientConfig 取令牌"() {
        given:
        def config = ClientConfig.builder().queueCapacity(10).token("cfg-token").build()

        when:
        HttpMessageSender.of(config, endpoint()).send([1] as byte[])

        then:
        received[0].token == "cfg-token"
    }

    def "非 2xx 抛异常而不是静默成功"() {
        given:
        status = 500
        def sender = new HttpMessageSender(endpoint(), "", 2000L)

        when:
        sender.send([1] as byte[])

        then:
        def error = thrown(IllegalStateException)
        error.message.contains("500")
    }

    def "端点不可达时抛不检查异常，交由 SDK 吞掉"() {
        given: "一个刚释放、没人监听的端口"
        int port
        new ServerSocket(0).withCloseable { socket -> port = socket.localPort }

        when:
        new HttpMessageSender("http://127.0.0.1:${port}/api/v1/ingest", "", 500L).send([1] as byte[])

        then:
        thrown(UncheckedIOException)
    }

    def "负载超过 gzipThresholdBytes 且压缩收益为正时自动 Gzip 压缩并携带 Content-Encoding"() {
        given:
        byte[] raw = ("neocat-compressible-payload-" * 200).getBytes(StandardCharsets.UTF_8)
        def sender = new HttpMessageSender(endpoint(), "", 2000L, 128)

        when:
        sender.send(raw)

        then:
        received.size() == 1
        received[0].encoding == "gzip"
        received[0].payload.length < raw.length
        def decompressed = new GZIPInputStream(new ByteArrayInputStream(received[0].payload)).bytes
        decompressed == raw
    }

    def "202 响应体包含 IngestResponse 时解析服务端丢弃计数与状态码"() {
        given:
        responseBody = IngestResponse.newBuilder()
                .setStatus(Status.DROPPED)
                .setCode("QUEUE_FULL")
                .setAcceptedTrees(1)
                .setDroppedTrees(4)
                .build()
                .toByteArray()
        def sender = new HttpMessageSender(endpoint(), "", 2000L)

        when:
        def result = sender.sendDetailed([1, 2, 3] as byte[])

        then:
        result.httpStatus == 202
        result.status == Status.DROPPED
        result.code == "QUEUE_FULL"
        result.acceptedTrees == 1
        result.droppedTrees == 4
    }

    def "401 拒绝响应解析 IngestResponse 状态与错误码并抛 IngestSendException"() {
        given:
        status = 401
        responseBody = IngestResponse.newBuilder()
                .setStatus(Status.REJECTED)
                .setCode("20001")
                .setMessage("上报令牌缺失或无效")
                .build()
                .toByteArray()
        def sender = new HttpMessageSender(endpoint(), "wrong-secret", 2000L)

        when:
        sender.send([1, 2] as byte[])

        then:
        def error = thrown(IngestSendException)
        error.httpStatus == 401
        error.status == Status.REJECTED
        error.code == "20001"
        error.message.contains("401")
        error.message.contains("20001")
        !error.message.contains("wrong-secret")
    }
}
