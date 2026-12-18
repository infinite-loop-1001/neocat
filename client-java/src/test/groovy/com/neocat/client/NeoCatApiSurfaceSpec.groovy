package com.neocat.client

import com.neocat.protocol.ingest.v1.Kind
import spock.lang.Specification

import java.lang.reflect.Modifier

/**
 * 技术设计 04 §8.2 示例依赖的 API 面：{@code ClientConfig.builder()}、
 * {@code NeoCat.init(config)}、{@code Transaction.setStatus(Throwable)}、
 * {@code Event.SUCCESS}、{@code shutdown()}。
 *
 * <p>这些签名是「文档示例能直接跑」的前提；示例一旦与实现脱节，接入方复制过去就编译失败。
 */
class NeoCatApiSurfaceSpec extends Specification {

    CollectingSender sender
    ClientConfig config

    def setup() {
        sender = new CollectingSender()
        config = ClientConfig.builder().queueCapacity(1000).flushIntervalMillis(20L).build()
        NeoCat.init(config, "order", "10.0.0.8", sender)
    }

    def cleanup() {
        NeoCat.shutdown(200)
    }

    // ── ClientConfig.builder() ───────────────────────────────

    def "builder 只有 queueCapacity 必填，其余取默认值"() {
        when:
        def built = ClientConfig.builder().queueCapacity(10_000).build()

        then:
        built.queueCapacity() == 10_000
        built.batchSize() == 100
        built.maxBatchBytes() == ClientConfig.DEFAULT_MAX_BATCH_BYTES
        built.gzipThresholdBytes() == ClientConfig.DEFAULT_GZIP_THRESHOLD_BYTES
        built.maxNodesPerTree() == 2000
        built.flushIntervalMillis() == 1000L
        built.sendTimeoutMillis() == 3000L
        built.token() == ""
        built.endpoint() == ""
        built.serviceName() == ""
        built.instanceId() == ""
    }

    def "builder 覆盖全部运行参数"() {
        when:
        def built = ClientConfig.builder()
                .queueCapacity(1)
                .batchSize(7)
                .maxNodesPerTree(345)
                .flushIntervalMillis(50L)
                .sendTimeoutMillis(120L)
                .token("t")
                .endpoint("http://x/api/v1/ingest")
                .serviceName("order")
                .instanceId("10.0.0.1")
                .build()

        then:
        built.queueCapacity() == 1
        built.batchSize() == 7
        built.maxNodesPerTree() == 345
        built.flushIntervalMillis() == 50L
        built.sendTimeoutMillis() == 120L
        built.token() == "t"
        built.endpoint() == "http://x/api/v1/ingest"
        built.serviceName() == "order"
        built.instanceId() == "10.0.0.1"
    }

    def "builder 缺少 queueCapacity 时拒绝构建"() {
        when:
        ClientConfig.builder().build()

        then:
        def error = thrown(IllegalArgumentException)
        error.message.contains("queueCapacity")
    }

    def "builder 结果不受后续修改影响"() {
        given:
        def builder = ClientConfig.builder().queueCapacity(10)

        when:
        def built = builder.build()
        builder.queueCapacity(99)

        then:
        built.queueCapacity() == 10
    }

    def "非正数的可选参数回退默认值，与环境变量读取一致"() {
        when:
        def built = ClientConfig.builder()
                .queueCapacity(10)
                .batchSize(0)
                .maxNodesPerTree(-1)
                .flushIntervalMillis(0L)
                .sendTimeoutMillis(-1L)
                .build()

        then:
        built.batchSize() == ClientConfig.DEFAULT_BATCH_SIZE
        built.maxNodesPerTree() == ClientConfig.DEFAULT_MAX_NODES_PER_TREE
        built.flushIntervalMillis() == ClientConfig.DEFAULT_FLUSH_INTERVAL_MILLIS
        built.sendTimeoutMillis() == ClientConfig.DEFAULT_SEND_TIMEOUT_MILLIS
    }

    def "配置类不可变：没有 setter，字段全部 final"() {
        expect:
        ClientConfig.declaredFields.every {
            Modifier.isFinal(it.modifiers) || Modifier.isStatic(it.modifiers)
        }
        !ClientConfig.declaredMethods.any { it.name.startsWith("set") }
        Modifier.isFinal(ClientConfig.modifiers)
    }

    def "toString 不输出共享令牌"() {
        when:
        def built = ClientConfig.builder().queueCapacity(10).token("secret-token").build()

        then: "令牌参与鉴权，不能随日志外泄"
        !built.toString().contains("secret-token")
        built.toString().contains("queueCapacity=10")
    }

    def "记录 API 全部是静态方法"() {
        expect:
        ["newTransaction", "newRemoteCall", "logEvent", "logError", "logMetric", "logHeartbeat",
         "logJvmHeartbeat", "attachTrace", "injectTrace", "extractTrace", "currentTraceId", "currentMessageId",
         "clearTrace", "awaitFlush", "shutdown", "dropped", "sentBatches", "stats"].every { name ->
            def methods = NeoCat.declaredMethods.findAll { it.name == name }
            !methods.empty && methods.every { Modifier.isStatic(it.modifiers) }
        }
        NeoCat.constructors.length == 0
        !NeoCat.declaredMethods.any { it.name == 'create' }
    }

    // ── NeoCat.init(config) ───────────────────────────────

    def "init(config) 从配置读取服务名与实例，并自建 HTTP 发送器但不主动发请求"() {
        given:
        def built = ClientConfig.builder()
                .queueCapacity(100)
                .endpoint("http://127.0.0.1:1/api/v1/ingest")
                .serviceName("order")
                .instanceId("10.0.0.9")
                .flushIntervalMillis(20L)
                .build()
        NeoCat.init(built)

        expect: "初始化不发送数据，也不依赖任何真实端口"
        NeoCat.enabled()
        NeoCat.sentBatches() == 0

        when:
        NeoCat.shutdown()

        then:
        noExceptionThrown()
    }

    def "显式 init(config) 缺少必填项时明确失败且保留原客户端"() {
        when:
        NeoCat.init(ClientConfig.builder().queueCapacity(10).serviceName("order").instanceId("i").build())

        then:
        def error = thrown(IllegalArgumentException)
        error.message.contains("endpoint")
        NeoCat.enabled()
    }

    // ── Transaction.setStatus(Throwable) ────────────────────

    def "setStatus(Throwable) 置失败并携带异常名与栈"() {
        when:
        def tx = NeoCat.newTransaction("URL", "GET /orders")
        tx.setStatus(new IllegalArgumentException("bad id"))
        tx.complete()
        NeoCat.awaitFlush(2000)

        then:
        def node = sender.trees()[0].getNodes(0)
        node.kind == Kind.TRANSACTION
        node.status == Transaction.FAILURE
        node.hasException()
        node.getException().exceptionName == "java.lang.IllegalArgumentException"
        node.getException().exceptionMessage == "bad id"
        !node.getException().stackTrace.isBlank()
    }

    def "setStatus((Throwable) null) 不把成功的调用记成失败"() {
        when:
        def tx = NeoCat.newTransaction("URL", "GET /orders")
        tx.setStatus((Throwable) null)
        tx.complete()
        NeoCat.awaitFlush(2000)

        then:
        def node = sender.trees()[0].getNodes(0)
        node.status == Transaction.SUCCESS
        !node.hasException()
    }

    def "try/catch/finally 写法把异常捕获为失败记录且不改变业务异常"() {
        when: "业务异常照常冒泡"
        def tx = NeoCat.newTransaction("URL", "POST /orders")
        try {
            throw new IllegalStateException("boom")
        } catch (Exception e) {
            tx.setStatus(e)
            throw e
        } finally {
            tx.complete()
        }

        then:
        def error = thrown(IllegalStateException)
        error.message == "boom"

        when:
        NeoCat.awaitFlush(2000)

        then:
        def node = sender.trees()[0].getNodes(0)
        node.status == Transaction.FAILURE
        node.getException().exceptionName == "java.lang.IllegalStateException"
    }

    // ── Event 常量 ──────────────────────────────────────────

    def "Event.SUCCESS 与 Transaction.SUCCESS 同为协议成功值"() {
        expect:
        Event.SUCCESS == "0"
        Event.SUCCESS == Transaction.SUCCESS
    }

    // ── 无参 shutdown ───────────────────────────────────────

    def "无参 shutdown 使用配置的发送超时作为上限"() {
        given:
        def quick = ClientConfig.builder()
                .queueCapacity(100)
                .sendTimeoutMillis(150L)
                .flushIntervalMillis(10_000L)
                .build()
        NeoCat.init(quick, "order", "i", sender)

        when: "刷新间隔远大于停机上限，停机必须按配置上限返回"
        def startNanos = System.nanoTime()
        NeoCat.shutdown()
        def elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000

        then:
        elapsedMillis < 2000
    }

    def "shutdown 之后不再接受新记录"() {
        given:
        NeoCat.init(ClientConfig.builder().queueCapacity(10).build(),
                "order", "i", sender)
        NeoCat.shutdown(100)

        when:
        NeoCat.logEvent("business", "late", Event.SUCCESS)
        NeoCat.awaitFlush(300)

        then:
        sender.trees().isEmpty()
    }

    def "client-java 全部公开 API 面不暴露 Protobuf 或协议内部类型"() {
        given: "动态扫描 com.neocat.client 包下所有 public 类（含嵌套类）"
        def classesDir = new File(NeoCat.protectionDomain.codeSource.location.toURI())
        def clientPkgDir = new File(classesDir, 'com/neocat/client')
        def publicTypes = clientPkgDir.listFiles()
                .findAll { it.name.endsWith('.class') }
                .collect { Class.forName('com.neocat.client.' + it.name.replace('.class', '')) }
                .findAll { Modifier.isPublic(it.modifiers) }
        def forbiddenPrefixes = ['com.google.protobuf.', 'com.neocat.protocol.']
        def violations = []

        when:
        publicTypes.each { Class<?> type ->
            type.fields.each { field ->
                def desc = field.genericType.typeName
                if (forbiddenPrefixes.any { desc.contains(it) }) {
                    violations << "${type.simpleName}.${field.name}: ${desc}"
                }
            }
            type.constructors.each { ctor ->
                ctor.genericParameterTypes.each { param ->
                    if (forbiddenPrefixes.any { param.typeName.contains(it) }) {
                        violations << "${type.simpleName}(${param.typeName})"
                    }
                }
            }
            type.methods.each { method ->
                def ret = method.genericReturnType.typeName
                if (forbiddenPrefixes.any { ret.contains(it) }) {
                    violations << "${type.simpleName}#${method.name} -> ${ret}"
                }
                method.genericParameterTypes.each { param ->
                    if (forbiddenPrefixes.any { param.typeName.contains(it) }) {
                        violations << "${type.simpleName}#${method.name}(${param.typeName})"
                    }
                }
            }
        }

        then: "JvmHeartbeatSampler.payload 已收窄为包私有，对外零 Protobuf/Protocol 泄漏"
        publicTypes.size() >= 9
        !Modifier.isPublic(JvmHeartbeatSampler.getDeclaredMethod('payload', Map).modifiers)
        violations.isEmpty()
    }
}
