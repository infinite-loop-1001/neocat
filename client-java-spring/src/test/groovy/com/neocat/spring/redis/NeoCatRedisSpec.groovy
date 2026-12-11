package com.neocat.spring.redis

import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import com.neocat.client.Transaction
import com.neocat.spring.NeoCatSdkConfiguration
import com.neocat.spring.TestIngestDecoder
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.data.redis.connection.RedisConnection
import org.springframework.data.redis.connection.RedisConnectionFactory
import org.springframework.data.redis.connection.RedisStringCommands
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Redis 自动插桩测试（T3.5）。
 */
class NeoCatRedisSpec extends Specification {

    List<byte[]> payloads

    def setup() {
        payloads = new CopyOnWriteArrayList<>()
        def config = ClientConfig.builder().queueCapacity(1000).batchSize(1).flushIntervalMillis(20L).build()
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

    def "拦截 Redis 直接命令、3.x 子视图命令与 execute 命令，绝不泄露 Key 或 Value"() {
        given:
        byte[] key = "user:session:99887766".getBytes(StandardCharsets.UTF_8)
        byte[] secretVal = "secret-session-token".getBytes(StandardCharsets.UTF_8)
        def stringCmds = Stub(RedisStringCommands) {
            set(_ as byte[], _ as byte[]) >> true
        }
        def connection = Stub(RedisConnection) {
            get(_ as byte[]) >> secretVal
            stringCommands() >> stringCmds
            execute("EVAL", _ as byte[][]) >> "ok"
            isClosed() >> false
        }
        def factory = Stub(RedisConnectionFactory) {
            getConnection() >> connection
        }
        def wrapped = NeoCatRedisProxy.wrap(factory)

        when:
        def conn = wrapped.getConnection()
        conn.get(key)
        conn.stringCommands().set(key, secretVal)
        conn.execute("eval")
        conn.isClosed()
        conn.close()

        then: "只记录 3 条 Redis 命令（不含 isClosed / close）"
        def list = trees()
        list.size() == 3
        list*.getNodes(0)*.kind == [TestIngestDecoder.kind('TRANSACTION'), TestIngestDecoder.kind('TRANSACTION'), TestIngestDecoder.kind('TRANSACTION')]
        list*.getNodes(0)*.category == ["CACHE", "CACHE", "CACHE"]
        list*.getNodes(0)*.name == ["Redis.GET", "Redis.SET", "Redis.EVAL"]

        and: "严禁把完整 Key 或 Value 写入任何节点"
        list.every { !it.toString().contains("99887766") && !it.toString().contains("secret-session-token") }
    }

    def "Redis 命令异常标记失败并原样重抛"() {
        given:
        def connection = Stub(RedisConnection) {
            get(_ as byte[]) >> { throw new IllegalStateException("redis timeout") }
        }
        def wrapped = NeoCatRedisProxy.wrap(Stub(RedisConnectionFactory) { getConnection() >> connection })

        when:
        try {
            wrapped.getConnection().get("k".bytes)
        } catch (IllegalStateException ignored) {
            // 预期重抛
        }

        then:
        def list = trees()
        list.size() == 1
        list[0].getNodes(0).status == Transaction.FAILURE
        list[0].getNodes(0).exception.exceptionName == IllegalStateException.name
    }

    def "自动装配默认包装 RedisConnectionFactory，关闭开关后不包装"() {
        given:
        def runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatRedisConfiguration))
                .withBean(RedisConnectionFactory, { Stub(RedisConnectionFactory) })

        expect:
        runner.run { context ->
            assert NeoCatRedisProxy.isWrapped(context.getBean(RedisConnectionFactory))
        }
        runner.withPropertyValues("neocat.instrumentation.redis.enabled=false").run { context ->
            assert !NeoCatRedisProxy.isWrapped(context.getBean(RedisConnectionFactory))
        }
    }
}
