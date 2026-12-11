package com.neocat

import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import com.neocat.protocol.ingest.v1.IngestRequest
import com.neocat.protocol.ingest.v1.Kind
import com.neocat.spring.NeoCatHeartbeatConfiguration
import com.neocat.spring.NeoCatSdkConfiguration
import com.neocat.spring.NeoCatWebConfiguration
import com.neocat.spring.NeoCatWebInterceptor
import com.neocat.spring.NeoCatWebProperties
import com.neocat.spring.sql.NeoCatSqlBeanPostProcessor
import com.neocat.spring.sql.NeoCatSqlConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.core.io.ClassPathResource
import org.springframework.core.io.support.PropertiesLoaderUtils
import org.springframework.http.ResponseEntity
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.handler.MappedInterceptor
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/**
 * T4.3 自监控（dogfooding）离线接线与防递归边界校验：
 * <ol>
 *   <li>校验 {@code application.properties} 正确配置 {@code /api/v1/ingest} 排除白名单与 SQL 代理防递归开关；</li>
 *   <li>校验 {@code neocat-client-java-spring} 自动装配在后端上下文生效且不代理后端 ClickHouse/MySQL DataSource；</li>
 *   <li>校验同 JVM 内 SDK shaded 协议编码的字节流可被后端未重定位的 {@link IngestRequest} 无损解码，
 *       且 {@code POST /api/v1/ingest} 不进入 Web 拦截器而业务路由正常按路由模板打点。</li>
 * </ol>
 */
class SelfObservationWiringSpec extends Specification {

    def cleanup() {
        NeoCat.shutdown(300)
    }

    def "application.properties 声明了 /api/v1/ingest 防递归排除与 SQL 全局代理关闭"() {
        given:
        def props = PropertiesLoaderUtils.loadProperties(new ClassPathResource('application.properties'))
        def runner = new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        NeoCatSdkConfiguration,
                        NeoCatWebConfiguration,
                        NeoCatHeartbeatConfiguration,
                        NeoCatSqlConfiguration))
                .withPropertyValues(
                        'neocat.web.exclude-patterns=' + props.getProperty('neocat.web.exclude-patterns'),
                        'neocat.instrumentation.sql.enabled=' + props.getProperty('neocat.instrumentation.sql.enabled'))

        expect:
        props.getProperty('neocat.web.exclude-patterns').split(',')*.trim().containsAll(['/api/v1/ingest', '/api/v1/ingest/**'])
        props.getProperty('neocat.instrumentation.sql.enabled') == 'false'

        and: "Web 与 Heartbeat 自动装配生效，但全局 SQL DataSource 代理处于关闭状态"
        runner.run { context ->
            assert context.getBeansOfType(NeoCatWebInterceptor).size() == 1
            def webProps = context.getBean(NeoCatWebProperties)
            assert webProps.excludePatterns.contains('/api/v1/ingest')
            assert webProps.excludePatterns.contains('/api/v1/ingest/**')
            assert context.getBeansOfType(NeoCatSqlBeanPostProcessor).isEmpty()
        }
    }

    def "自监控拦截业务路由且跳过 /api/v1/ingest，SDK shaded 输出与后端原生 IngestRequest 线协议互通"() {
        given:
        def props = PropertiesLoaderUtils.loadProperties(new ClassPathResource('application.properties'))
        def excludes = props.getProperty('neocat.web.exclude-patterns').split(',')*.trim() as String[]
        def payloads = new CopyOnWriteArrayList<byte[]>()
        def sender = new MessageSender() {
            @Override
            void send(byte[] payload) {
                payloads.add(payload)
            }
        }
        NeoCat.init(
                ClientConfig.builder().queueCapacity(100).batchSize(10).flushIntervalMillis(20L).build(),
                'neocat-backend',
                '127.0.0.1',
                sender)
        def interceptor = new NeoCatWebInterceptor(new NeoCatWebProperties())
        def mappedInterceptor = new MappedInterceptor(['/**'] as String[], excludes, interceptor)
        def mockMvc = MockMvcBuilders.standaloneSetup(new ProbeController())
                .addInterceptors(mappedInterceptor)
                .build()

        when: "分别请求上报入口与业务接口"
        mockMvc.perform(post('/api/v1/ingest')).andExpect(status().isAccepted())
        mockMvc.perform(get('/api/orgs/42')).andExpect(status().isOk())
        def flushed = NeoCat.awaitFlush(2000)

        then: "仅业务路由被记录，/api/v1/ingest 被排除，且字节流被后端原生 IngestRequest 正确反序列化"
        flushed
        def trees = payloads.collect { IngestRequest.parseFrom(it) }.collectMany { it.treesList }
        trees.size() == 1
        trees[0].serviceName == 'neocat-backend'
        trees[0].nodesCount == 1
        trees[0].getNodes(0).kind == Kind.TRANSACTION
        trees[0].getNodes(0).category == 'URL'
        trees[0].getNodes(0).name == 'GET /api/orgs/{id}'
        trees[0].getNodes(0).status == '0'
    }

    @RestController
    static class ProbeController {

        @PostMapping('/api/v1/ingest')
        ResponseEntity<String> ingest() {
            return ResponseEntity.accepted().body('ok')
        }

        @GetMapping('/api/orgs/{id}')
        String orgDetail(@PathVariable('id') long id) {
            return "org-${id}"
        }
    }
}
