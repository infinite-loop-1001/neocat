package com.neocat.spring

import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import com.neocat.client.TraceHeaders
import com.neocat.client.Transaction
import jakarta.servlet.DispatcherType
import org.slf4j.MDC
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.servlet.HandlerMapping
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Spring MVC 入口拦截器：把 try / catch / finally 的手写打点变成框架回调。
 *
 * <p>不启动 Servlet 容器：直接驱动 {@code preHandle} / {@code afterCompletion}，
 * 断言的是「记录了什么」而不是 MVC 自身行为。
 */
class NeoCatWebInterceptorSpec extends Specification {

    CollectingSender sender
    NeoCatWebInterceptor interceptor

    def setup() {
        sender = new CollectingSender()
        NeoCat.init(quickConfig(), "order", "10.0.0.8", sender)
        interceptor = new NeoCatWebInterceptor("URL", ["X-NeoCat-Skip"])
    }

    def cleanup() {
        NeoCat.shutdown(200)
    }

    private static ClientConfig quickConfig() {
        return ClientConfig.builder().queueCapacity(1000).flushIntervalMillis(20L).build()
    }

    private List<Object> treesAfterFlush() {
        NeoCat.awaitFlush(2000)
        return sender.trees()
    }

    def "请求完成时产生一条 URL Transaction，名字为 METHOD + 路径"() {
        given:
        def request = new MockHttpServletRequest("POST", "/orders")
        def response = new MockHttpServletResponse()

        when:
        interceptor.preHandle(request, response, new Object())
        interceptor.afterCompletion(request, response, new Object(), null)

        then:
        def nodes = treesAfterFlush()*.getNodes(0)
        nodes.size() == 1
        nodes[0].kind == TestIngestDecoder.kind('TRANSACTION')
        nodes[0].category == "URL"
        nodes[0].name == "POST /orders"
        nodes[0].status == Transaction.SUCCESS
    }

    def "查询串不进入记录名"() {
        given:
        def request = new MockHttpServletRequest("GET", "/orders")
        request.setQueryString("token=secret&page=2")
        request.requestURI = "/orders"

        when:
        interceptor.preHandle(request, new MockHttpServletResponse(), new Object())
        interceptor.afterCompletion(request, new MockHttpServletResponse(), new Object(), null)

        then:
        treesAfterFlush()[0].getNodes(0).name == "GET /orders"
    }

    def "优先采用 Spring MVC 路由模板属性作为记录名，避免路径参数高基数"() {
        given:
        def request = new MockHttpServletRequest("GET", "/api/orgs/987654321")
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/orgs/{id}")

        when:
        interceptor.preHandle(request, new MockHttpServletResponse(), new Object())
        interceptor.afterCompletion(request, new MockHttpServletResponse(), new Object(), null)

        then:
        treesAfterFlush()[0].getNodes(0).name == "GET /api/orgs/{id}"
    }

    def "业务异常置失败并携带异常名"() {
        given:
        def request = new MockHttpServletRequest("POST", "/orders")
        def response = new MockHttpServletResponse()
        def failure = new IllegalStateException("boom")

        when:
        interceptor.preHandle(request, response, new Object())
        interceptor.afterCompletion(request, response, new Object(), failure)

        then:
        def node = treesAfterFlush()[0].getNodes(0)
        node.status == Transaction.FAILURE
        node.getException().exceptionName == "java.lang.IllegalStateException"
        node.getException().exceptionMessage == "boom"
    }

    def "异常已被控制器消化时按响应码判失败"() {
        given:
        def request = new MockHttpServletRequest("GET", "/orders/404")
        def response = new MockHttpServletResponse()
        response.setStatus(404)

        when:
        interceptor.preHandle(request, response, new Object())
        interceptor.afterCompletion(request, response, new Object(), null)

        then:
        treesAfterFlush()[0].getNodes(0).status == Transaction.FAILURE
    }

    def "2xx 与 3xx 仍记为成功"() {
        given:
        def request = new MockHttpServletRequest("GET", "/orders")
        def response = new MockHttpServletResponse()
        response.setStatus(status)

        when:
        interceptor.preHandle(request, response, new Object())
        interceptor.afterCompletion(request, response, new Object(), null)

        then:
        treesAfterFlush()[0].getNodes(0).status == Transaction.SUCCESS

        where:
        status << [200, 201, 204, 304]
    }

    def "preHandle 从不拒绝请求"() {
        expect:
        interceptor.preHandle(new MockHttpServletRequest("GET", "/anything"), new MockHttpServletResponse(), new Object())
    }

    def "带白名单 Header 的请求不产生记录"() {
        given:
        def request = new MockHttpServletRequest("GET", "/health")
        request.addHeader("X-NeoCat-Skip", "1")

        when:
        interceptor.preHandle(request, new MockHttpServletResponse(), new Object())
        interceptor.afterCompletion(request, new MockHttpServletResponse(), new Object(), null)

        then:
        treesAfterFlush().isEmpty()
    }

    def "白名单 Header 未配置时不跳过任何请求"() {
        given:
        def strict = new NeoCatWebInterceptor("URL", [])
        def request = new MockHttpServletRequest("GET", "/health")
        request.addHeader("X-NeoCat-Skip", "1")

        when:
        strict.preHandle(request, new MockHttpServletResponse(), new Object())
        strict.afterCompletion(request, new MockHttpServletResponse(), new Object(), null)

        then:
        treesAfterFlush().size() == 1
    }

    def "没有 preHandle 的请求（已被其他拦截器短路）不记录"() {
        when:
        interceptor.afterCompletion(new MockHttpServletRequest("GET", "/x"), new MockHttpServletResponse(),
                new Object(), null)

        then:
        treesAfterFlush().isEmpty()
    }

    def "重复 afterCompletion 只记录一次"() {
        given:
        def request = new MockHttpServletRequest("GET", "/orders")
        def response = new MockHttpServletResponse()
        interceptor.preHandle(request, response, new Object())

        when:
        interceptor.afterCompletion(request, response, new Object(), null)
        interceptor.afterCompletion(request, response, new Object(), null)

        then:
        treesAfterFlush().size() == 1
    }

    def "异步/错误页转发（非 REQUEST 分发）不重复建 Transaction"() {
        given:
        def request = new MockHttpServletRequest("GET", "/orders")
        request.setDispatcherType(dispatchType)

        when:
        def proceed = interceptor.preHandle(request, new MockHttpServletResponse(), new Object())

        then:
        proceed
        treesAfterFlush().isEmpty()

        where:
        dispatchType << [DispatcherType.ASYNC, DispatcherType.ERROR]
    }

    def "记录名取自定义 category"() {
        given:
        def custom = new NeoCatWebInterceptor("CALL", [])
        def request = new MockHttpServletRequest("GET", "/orders")

        when:
        custom.preHandle(request, new MockHttpServletResponse(), new Object())
        custom.afterCompletion(request, new MockHttpServletResponse(), new Object(), null)

        then:
        treesAfterFlush()[0].getNodes(0).category == "CALL"
    }

    def "业务可从请求属性取出当前 Transaction 补充状态"() {
        given:
        def request = new MockHttpServletRequest("POST", "/orders")
        def response = new MockHttpServletResponse()

        when:
        interceptor.preHandle(request, response, new Object())
        def current = NeoCatWebInterceptor.currentTransaction(request)
        current.setStatus("REDIRECT")
        interceptor.afterCompletion(request, response, new Object(), null)

        then:
        current != null
        treesAfterFlush()[0].getNodes(0).status == "REDIRECT"
    }

    def "请求结束后属性被清掉，不跨请求泄漏"() {
        given:
        def request = new MockHttpServletRequest("GET", "/orders")
        def response = new MockHttpServletResponse()
        interceptor.preHandle(request, response, new Object())

        when:
        interceptor.afterCompletion(request, response, new Object(), null)

        then:
        NeoCatWebInterceptor.currentTransaction(request) == null
    }

    def "请求结束和异步移交清除线程局部 trace"() {
        given:
        def reqTrace = '4bf92f3577b34da6a3ce929d0e0e4736'
        def reqCaller = '00f067aa0ba902b7'
        def asyncTrace = '99f92f3577b34da6a3ce929d0e0e4736'
        def asyncCaller = 'b7ad6b7169203331'
        def request = new MockHttpServletRequest("GET", "/services")
        def response = new MockHttpServletResponse()
        NeoCat.attachTrace(reqTrace, reqCaller)
        interceptor.preHandle(request, response, new Object())

        when:
        interceptor.afterCompletion(request, response, new Object(), null)
        NeoCat.logEvent('business', 'after-completion', '0')
        NeoCat.attachTrace(asyncTrace, asyncCaller)
        interceptor.afterConcurrentHandlingStarted(request, response, new Object())
        NeoCat.logEvent('business', 'after-handoff', '0')

        then:
        def trees = treesAfterFlush()
        def svcTree = trees.find { it.getNodes(0).name == 'GET /services' }
        svcTree.traceId == reqTrace
        svcTree.callerNodeId == reqCaller
        trees.findAll { it.getNodes(0).name.startsWith('after-') }.every {
            it.callerNodeId == '' && it.rootMessageId == it.messageId
        }
    }

    def "拦截器顺序常量先于业务拦截器"() {
        expect:
        NeoCatWebInterceptor.ORDER == Integer.MIN_VALUE
    }

    def 'MVC 请求根事务收拢业务层多级 Transaction Event，响应结束仅提交一棵树'() {
        given:
        def request = new MockHttpServletRequest('POST', '/orders')
        def response = new MockHttpServletResponse()

        when:
        interceptor.preHandle(request, response, new Object())
        def service = NeoCat.newTransaction('CALL', 'createOrder')
        def sql = NeoCat.newTransaction('SQL', 'insert')
        NeoCat.logEvent('business', 'created', '0')
        sql.complete()
        service.complete()

        then:
        treesAfterFlush().empty

        when:
        interceptor.afterCompletion(request, response, new Object(), null)

        then:
        def trees = treesAfterFlush()
        trees.size() == 1
        def nodes = trees[0].nodesList
        nodes*.name == ['POST /orders', 'createOrder', 'insert', 'created']
        nodes[1].parentNodeId == nodes[0].nodeId
        nodes[2].parentNodeId == nodes[1].nodeId
        nodes[3].parentNodeId == nodes[2].nodeId
    }

    def 'Servlet 异步移交解除线程绑定但不丢根树，异步完成不再拆分子节点'() {
        given:
        def request = new MockHttpServletRequest('GET', '/async')
        def response = new MockHttpServletResponse()
        interceptor.preHandle(request, response, new Object())
        NeoCat.logEvent('business', 'before-handoff', '0')

        when:
        interceptor.afterConcurrentHandlingStarted(request, response, new Object())
        def nextRequest = new MockHttpServletRequest('GET', '/next')
        interceptor.preHandle(nextRequest, response, new Object())
        def async = Thread.start { interceptor.afterCompletion(request, response, new Object(), null) }
        async.join(2000)
        NeoCat.logEvent('business', 'next-event', '0')
        interceptor.afterCompletion(nextRequest, response, new Object(), null)

        then:
        def trees = treesAfterFlush()
        trees.size() == 2
        trees.find { it.getNodes(0).name == 'GET /async' }.nodesList*.name == ['GET /async', 'before-handoff']
        trees.find { it.getNodes(0).name == 'GET /next' }.nodesList*.name == ['GET /next', 'next-event']
    }

    def 'preHandle 自动提取上游 W3C traceparent/tracestate 并同步写入 SLF4J MDC，结束后恢复原值'() {
        given:
        def traceId = '4bf92f3577b34da6a3ce929d0e0e4736'
        def callerNodeId = '00f067aa0ba902b7'
        def upstreamMsgId = "${traceId}-1111111111111111"
        def rootMsgId = "${traceId}-2222222222222222"
        MDC.put(NeoCatWebInterceptor.DEFAULT_MDC_TRACE_ID_KEY, 'pre-existing-mdc')
        MDC.put(NeoCatWebInterceptor.DEFAULT_MDC_MESSAGE_ID_KEY, 'pre-existing-msg-id')
        def request = new MockHttpServletRequest('GET', '/orders/42')
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, '/orders/{id}')
        request.addHeader(TraceHeaders.TRACEPARENT, "00-${traceId}-${callerNodeId}-01")
        request.addHeader(TraceHeaders.TRACESTATE, "neocat=p:${upstreamMsgId};r:${rootMsgId},envoy=abc")
        request.addHeader(TraceHeaders.TRACESTATE, 'congo=xyz')
        def response = new MockHttpServletResponse()
        def outbound = [:]

        when:
        interceptor.preHandle(request, response, new Object())
        String mdcDuringRequest = MDC.get(NeoCatWebInterceptor.DEFAULT_MDC_TRACE_ID_KEY)
        String mdcMessageIdDuringRequest = MDC.get(NeoCatWebInterceptor.DEFAULT_MDC_MESSAGE_ID_KEY)
        NeoCat.injectTrace { k, v -> outbound[k] = v }
        interceptor.afterCompletion(request, response, new Object(), null)
        String mdcAfterRequest = MDC.get(NeoCatWebInterceptor.DEFAULT_MDC_TRACE_ID_KEY)
        String mdcMessageIdAfterRequest = MDC.get(NeoCatWebInterceptor.DEFAULT_MDC_MESSAGE_ID_KEY)

        then:
        mdcDuringRequest == traceId
        mdcAfterRequest == 'pre-existing-mdc'
        mdcMessageIdAfterRequest == 'pre-existing-msg-id'
        def trees = treesAfterFlush()
        trees.size() == 1
        mdcMessageIdDuringRequest == trees[0].messageId
        outbound[TraceHeaders.TRACESTATE] == "neocat=p:${trees[0].messageId};r:${rootMsgId},envoy=abc,congo=xyz"
        trees[0].traceId == traceId
        trees[0].callerNodeId == callerNodeId
        trees[0].parentMessageId == upstreamMsgId
        trees[0].rootMessageId == rootMsgId
        trees[0].getNodes(0).name == 'GET /orders/{id}'

        cleanup:
        MDC.remove(NeoCatWebInterceptor.DEFAULT_MDC_TRACE_ID_KEY)
        MDC.remove(NeoCatWebInterceptor.DEFAULT_MDC_MESSAGE_ID_KEY)
    }

    def '关闭 MDC 开关时不写入 SLF4J MDC'() {
        given:
        MDC.remove(NeoCatWebInterceptor.DEFAULT_MDC_TRACE_ID_KEY)
        MDC.remove(NeoCatWebInterceptor.DEFAULT_MDC_MESSAGE_ID_KEY)
        def noMdc = new NeoCatWebInterceptor('URL', [], false, NeoCatWebInterceptor.DEFAULT_MDC_TRACE_ID_KEY)
        def request = new MockHttpServletRequest('GET', '/ping')
        request.addHeader(TraceHeaders.TRACEPARENT, '00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01')
        def response = new MockHttpServletResponse()

        when:
        noMdc.preHandle(request, response, new Object())
        String during = MDC.get(NeoCatWebInterceptor.DEFAULT_MDC_TRACE_ID_KEY)
        String duringMessageId = MDC.get(NeoCatWebInterceptor.DEFAULT_MDC_MESSAGE_ID_KEY)
        noMdc.afterCompletion(request, response, new Object(), null)

        then:
        during == null
        duringMessageId == null
    }

    def 'Spring 适配层类路径不携带 Guava 依赖'() {
        expect:
        this.class.classLoader.getResource('com/google/common') == null
    }

    /** 收集 payload 的发送替身。 */
    static final class CollectingSender implements MessageSender {

        private final List<byte[]> payloads = new CopyOnWriteArrayList<>()

        @Override
        void send(byte[] payload) {
            payloads << payload
        }

        List<Object> trees() {
            return TestIngestDecoder.parseTrees(payloads)
        }
    }
}
