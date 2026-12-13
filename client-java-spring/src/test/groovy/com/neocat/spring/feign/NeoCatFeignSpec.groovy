package com.neocat.spring.feign

import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import com.neocat.client.TraceHeaders
import com.neocat.client.Transaction
import com.neocat.spring.NeoCatSdkConfiguration
import com.neocat.spring.TestIngestDecoder
import feign.Client
import feign.Request
import feign.RequestTemplate
import feign.Response
import feign.Target
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

/**
 * OpenFeign 自动插桩测试（T3.3）。
 */
class NeoCatFeignSpec extends Specification {

    List<byte[]> payloads
    ClientConfig config

    def setup() {
        payloads = new CopyOnWriteArrayList<>()
        config = ClientConfig.builder().queueCapacity(1000).batchSize(1).flushIntervalMillis(20L).build()
        NeoCat.init(config, "order-service", "10.0.0.8", { byte[] p -> payloads << p } as MessageSender)
    }

    def cleanup() {
        NeoCat.clearTrace()
        NeoCat.shutdown(300)
    }

    private List<Object> trees() {
        NeoCat.awaitFlush(2000)
        return TestIngestDecoder.parseTrees(payloads)
    }

    private static Request sampleRequest(String url, String serviceName, String templatePath) {
        def template = new RequestTemplate()
        template.method(Request.HttpMethod.GET)
        template.uri(templatePath)
        template.feignTarget(new Target.HardCodedTarget<>(Object, serviceName, "http://10.0.0.12:8080"))
        return Request.create(Request.HttpMethod.GET, url, [:], null, StandardCharsets.UTF_8, template)
    }

    def "OpenFeign 调用生成带下游信息的 TRANSACTION(CALL) 节点并向出站请求注入 W3C traceparent"() {
        given:
        Request capturedOutbound = null
        Client delegate = { Request req, Request.Options opts ->
            capturedOutbound = req
            return Response.builder()
                    .status(200)
                    .reason("OK")
                    .request(req)
                    .headers([:])
                    .body("ok", StandardCharsets.UTF_8)
                    .build()
        } as Client
        def wrapped = new NeoCatFeignClient(delegate)

        when:
        try (def root = NeoCat.newTransaction("URL", "POST /checkout")) {
            wrapped.execute(sampleRequest("http://10.0.0.12:8080/payments/123?secret=1", "pay-service", "/payments/{id}"),
                    new Request.Options())
        }

        then:
        def list = trees()
        list.size() == 1
        def tree = list[0]
        tree.nodesCount == 2

        def callNode = tree.getNodes(1)
        callNode.kind == TestIngestDecoder.kind('TRANSACTION')
        callNode.category == "CALL"
        callNode.name == "GET /payments/{id}"
        callNode.status == Transaction.SUCCESS
        callNode.remoteCall.downstreamService == "pay-service"
        callNode.remoteCall.downstreamAddress == "10.0.0.12:8080"
        callNode.remoteCall.callType == "HTTP"
        callNode.tagsMap["http.status"] == "200"

        and: "出站 Header 已注入标准 W3C traceparent，指向当前 CALL 事务的 nodeId"
        capturedOutbound.headers()[TraceHeaders.TRACEPARENT].first() == "00-${tree.traceId}-${callNode.nodeId}-01"
    }

    def "下游返回 5xx 或抛出 IOException 时标记失败并原样传播异常"() {
        given:
        Client status500 = { Request req, Request.Options opts ->
            return Response.builder().status(503).reason("Unavailable").request(req).headers([:]).build()
        } as Client
        Client broken = { Request req, Request.Options opts ->
            throw new IOException("connection reset")
        } as Client

        when:
        new NeoCatFeignClient(status500).execute(
                sampleRequest("http://10.0.0.12:8080/pay", "pay-service", "/pay"), new Request.Options())
        try {
            new NeoCatFeignClient(broken).execute(
                    sampleRequest("http://10.0.0.12:8080/pay", "pay-service", "/pay"), new Request.Options())
        } catch (IOException ignored) {
            // 预期重抛
        }

        then:
        def list = trees()
        list.size() == 2
        list[0].getNodes(0).status == Transaction.FAILURE
        list[0].getNodes(0).tagsMap["http.status"] == "503"
        list[1].getNodes(0).status == Transaction.FAILURE
        list[1].getNodes(0).exception.exceptionName == IOException.name
    }

    def "自动装配默认包装 feign.Client，关闭开关后不包装"() {
        given:
        def runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatFeignConfiguration))
                .withBean(Client, { Stub(Client) })

        expect:
        runner.run { context ->
            assert context.getBean(Client) instanceof NeoCatFeignClient
        }
        runner.withPropertyValues("neocat.instrumentation.feign.enabled=false").run { context ->
            assert !(context.getBean(Client) instanceof NeoCatFeignClient)
        }
    }
}
