package com.neocat.client

import com.sun.net.httpserver.HttpServer
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList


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

    def setup() {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/ingest") { exchange ->
            received << [method  : exchange.requestMethod,
                         type    : exchange.requestHeaders.getFirst("Content-Type"),
                         token   : exchange.requestHeaders.getFirst("X-NC-Token"),
                         payload : exchange.requestBody.bytes.toList()]
            exchange.sendResponseHeaders(status, -1)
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
        received[0].payload == [1, 2, 3, 4, 5]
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
}
