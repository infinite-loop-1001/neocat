package com.neocat.spring

import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.HandlerInterceptor
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get

/**
 * 端到端接线：拦截器真的被 MVC 调用，白名单路径真的不进拦截器。
 *
 * <p>用 {@code standaloneSetup} 起一条最小 MVC 链路，不连数据库、不连中间件；
 * 断言的是「请求 → 记录」这条线通着，而不是某个方法被单独调用。
 */
class NeoCatWebMvcSpec extends Specification {

    CollectingSender sender
    MockMvc mvc

    def setup() {
        sender = new CollectingSender()
        NeoCat.init(ClientConfig.builder().queueCapacity(1000).flushIntervalMillis(20L).build(),
                "order", "10.0.0.8", sender)

        def properties = new NeoCatWebProperties()
        def interceptor = new NeoCatWebInterceptor(properties)
        def registry = new RecordingRegistry()
        new NeoCatWebConfiguration().neocatWebMvcConfigurer(interceptor, properties).addInterceptors(registry)

        mvc = MockMvcBuilders.standaloneSetup(new OrdersController())
                .addInterceptors(registry.all().toArray(new HandlerInterceptor[0]))
                .build()
    }

    def cleanup() {
        NeoCat.shutdown(300)
    }

    private List<Object> trees() {
        NeoCat.awaitFlush(3000)
        return sender.trees()
    }

    def "走完 MVC 链路后产生一条 URL 记录"() {
        when:
        def response = mvc.perform(get("/orders")).andReturn().response

        then:
        response.status == 200
        def nodes = trees()*.getNodes(0)
        nodes.size() == 1
        nodes[0].name == "GET /orders"
        nodes[0].status == "0"
    }

    def "控制器抛异常时记录为失败，同时异常照常冒泡"() {
        when:
        mvc.perform(get("/orders/boom"))

        then:
        def error = thrown(Exception)
        error.cause instanceof IllegalStateException || error instanceof IllegalStateException

        when:
        def nodes = trees()*.getNodes(0)

        then:
        nodes.size() == 1
        nodes[0].name == "GET /orders/boom"
        nodes[0].status == "ERROR"
        nodes[0].getException().exceptionName == "java.lang.IllegalStateException"
    }

    def "白名单路径不进拦截器，不产生记录"() {
        when:
        mvc.perform(get("/actuator/health"))

        then:
        trees().isEmpty()
    }

    def "带路径参数的路由收敛为统一模板名"() {
        when:
        mvc.perform(get("/orders/1001"))
        mvc.perform(get("/orders/2002"))

        then:
        def nodes = trees()*.getNodes(0)
        nodes.size() == 2
        nodes*.name == ["GET /orders/{id}", "GET /orders/{id}"]
    }

    /** 最小控制器：正常返回与抛异常各一条。 */
    @RestController
    static class OrdersController {

        @GetMapping("/orders")
        String orders() {
            return "ok"
        }

        @GetMapping("/orders/{id}")
        String orderById(@PathVariable("id") String id) {
            return id
        }

        @GetMapping("/orders/boom")
        String boom() {
            throw new IllegalStateException("boom")
        }

        @GetMapping("/actuator/health")
        String health() {
            return "UP"
        }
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

    /** 暴露 protected 的 {@code getInterceptors()}，用于把注册结果交给 standaloneSetup。 */
    static final class RecordingRegistry extends InterceptorRegistry {

        List<HandlerInterceptor> all() {
            return getInterceptors()
        }
    }
}
