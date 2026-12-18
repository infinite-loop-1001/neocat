package com.neocat.client

import com.neocat.protocol.ingest.v1.Kind
import spock.lang.Specification

/**
 * 迭代 2 节点表达力与 Trace 传播契约（T2.1 + T2.2）：
 * - Transaction / RemoteCallHandle / Event 自定义 tags 及上限保护
 * - RemoteCallHandle 异常堆栈与 downstreamAddress
 * - NeoCat.logError（带 Throwable / 纯文本）
 * - ExceptionInfo cause 链、深度上限、防循环与堆栈截断
 * - AutoCloseable（try-with-resources）与 Transaction.setDurationInMillis
 * - 框架无关传播 API：NeoCat.injectTrace / extractTrace / currentTraceId
 */
class NeoCatExpressivenessSpec extends Specification {

    CollectingSender sender

    def setup() {
        sender = new CollectingSender()
        def config = ClientConfig.builder()
                .queueCapacity(1000)
                .batchSize(10)
                .flushIntervalMillis(20L)
                .build()
        NeoCat.init(config, "order", "10.0.0.8", sender)
    }

    def cleanup() {
        NeoCat.clearTrace()
        NeoCat.shutdown(300)
    }

    // ── Tags 与上限保护 ───────────────────────────────────────

    def "Transaction、RemoteCallHandle 与 logEvent 均支持自定义 tags"() {
        when:
        try (def tx = NeoCat.newTransaction("URL", "POST /orders")) {
            tx.addTag("http.status", "200")
            tx.addTag("region", "cn-east")
            try (def call = NeoCat.newRemoteCall("pay", "HTTP", "POST /charge")) {
                call.setDownstreamAddress("10.0.0.12:8080")
                call.addTag("http.status", "201")
            }
            NeoCat.logEvent("SQL.Database", "jdbc:mysql://db-1:3306/orders", Event.SUCCESS, [db: "orders"])
        }
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 1
        def nodes = sender.trees()[0].nodesList
        nodes.size() == 3

        nodes[0].tagsMap == ["http.status": "200", region: "cn-east"]
        nodes[1].kind == Kind.TRANSACTION
        nodes[1].category == "CALL"
        nodes[1].remoteCall.downstreamService == "pay"
        nodes[1].remoteCall.downstreamAddress == "10.0.0.12:8080"
        nodes[1].tagsMap == ["http.status": "201"]
        nodes[2].kind == Kind.EVENT
        nodes[2].tagsMap == [db: "orders"]
    }

    def "tags 内置键数量上限、长度截断与非法键值过滤"() {
        when:
        def tx = NeoCat.newTransaction("CALL", "tag-guard")
        tx.addTag(null, "ignored")
        tx.addTag("   ", "ignored")
        tx.addTag("nullVal", null)
        tx.addTag("k" * 100, "v" * 1000)
        (1..40).each { tx.addTag("extra-$it", "val-$it") }
        tx.complete()
        tx.addTag("after-complete", "ignored")
        NeoCat.awaitFlush(2000)

        then:
        def tags = sender.trees()[0].getNodes(0).tagsMap
        tags.size() == ClientMessage.MAX_TAGS
        !tags.containsKey("nullVal")
        !tags.containsKey("after-complete")
        tags["k" * ClientMessage.MAX_TAG_KEY_LENGTH].length() == ClientMessage.MAX_TAG_VALUE_LENGTH
    }

    // ── RemoteCallHandle 异常与 AutoCloseable ─────────────────

    def "RemoteCallHandle 支持 setStatus(Throwable) 与 setException(Throwable)"() {
        when:
        try (def call = NeoCat.newRemoteCall("inventory", "HTTP", "POST /reserve")) {
            call.setDownstreamAddress(" 10.0.0.21:9000 ")
            call.setStatus(new IllegalStateException("timeout"))
        }
        NeoCat.awaitFlush(2000)

        then:
        def node = sender.trees()[0].getNodes(0)
        node.kind == Kind.TRANSACTION
        node.category == "CALL"
        node.status == Transaction.FAILURE
        node.remoteCall.status == Transaction.FAILURE
        node.remoteCall.downstreamAddress == "10.0.0.21:9000"
        node.hasException()
        node.exception.exceptionName == IllegalStateException.name
        node.exception.exceptionMessage == "timeout"
    }

    def "AutoCloseable 与显式 complete 幂等，不会重复提交树"() {
        when:
        try (def tx = NeoCat.newTransaction("CALL", "idempotent")) {
            tx.complete()
        }
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 1
    }

    // ── Transaction.setDurationInMillis ──────────────────────

    def "Transaction.setDurationInMillis 覆盖自动计时且将负值钳位到 0"() {
        when:
        try (def latency = NeoCat.newTransaction("Kafka.Latency", "orders:billing-group")) {
            latency.setDurationInMillis(3456L)
        }
        try (def clamped = NeoCat.newTransaction("Kafka.Latency", "orders:clock-skew")) {
            clamped.setDurationInMillis(-42L)
        }
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 2
        sender.trees()[0].getNodes(0).durationMs == 3456L
        sender.trees()[1].getNodes(0).durationMs == 0L
    }

    // ── NeoCat.logError 与 ExceptionInfo cause 链/截断 ────────

    def "NeoCat.logError 支持带异常和纯文本两种错误事件，均产出失败 EVENT"() {
        given:
        def immutableTags = Map.of("logger", "com.biz.OrderService")

        when:
        NeoCat.logError("Error", IllegalArgumentException.name, new IllegalArgumentException("bad arg"), immutableTags)
        NeoCat.logError("Error", "com.biz.OrderService", "库存扣减失败", immutableTags)
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 2

        def withEx = sender.trees()[0].getNodes(0)
        withEx.kind == Kind.EVENT
        withEx.category == "Error"
        withEx.status == Transaction.FAILURE
        withEx.hasException()
        withEx.exception.exceptionName == IllegalArgumentException.name
        withEx.tagsMap == [logger: "com.biz.OrderService"]

        def textOnly = sender.trees()[1].getNodes(0)
        textOnly.kind == Kind.EVENT
        textOnly.category == "Error"
        textOnly.name == "com.biz.OrderService"
        textOnly.status == Transaction.FAILURE
        !textOnly.hasException()
        textOnly.tagsMap == [logger: "com.biz.OrderService", "error.message": "库存扣减失败"]
    }

    def "ExceptionInfo 包含 cause 链、限制深度并防止循环 cause 与超长堆栈"() {
        given: "构造 7 层短帧 cause 链，独立验证深度上限"
        StackTraceElement[] shortFrame = [new StackTraceElement("com.biz.OrderService", "place", "OrderService.java", 42)] as StackTraceElement[]
        Throwable chain = new IOException("root-cause-io")
        chain.setStackTrace(shortFrame)
        (1..6).each { level ->
            def wrapped = new RuntimeException("wrap-$level", chain)
            wrapped.setStackTrace(shortFrame)
            chain = wrapped
        }

        and: "构造循环引用异常"
        def loopA = new IllegalStateException("loop-a")
        loopA.setStackTrace(shortFrame)
        def loopB = new IllegalStateException("loop-b", loopA)
        loopB.setStackTrace(shortFrame)
        loopA.initCause(loopB)

        and: "构造超大堆栈异常"
        def huge = new RuntimeException("huge")
        huge.setStackTrace((1..400).collect {
            new StackTraceElement("com.example.VeryLongClassNameForStackTruncationTest", "method_$it", "VeryLongFile.java", it)
        } as StackTraceElement[])

        when:
        NeoCat.logError("Error", "chain", chain)
        NeoCat.logError("Error", "loop", loopA)
        NeoCat.logError("Error", "huge", huge)
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 3

        def chainStack = sender.trees()[0].getNodes(0).exception.stackTrace
        chainStack.contains("Caused by: java.lang.RuntimeException: wrap-5")
        chainStack.contains("Caused by: java.lang.RuntimeException: wrap-1")
        chainStack.contains("cause depth limit reached")
        !chainStack.contains("root-cause-io")

        def loopStack = sender.trees()[1].getNodes(0).exception.stackTrace
        loopStack.contains("Caused by: java.lang.IllegalStateException: loop-b")

        def hugeStack = sender.trees()[2].getNodes(0).exception.stackTrace
        hugeStack.endsWith("... (truncated)")
        hugeStack.length() <= LocalMessageTree.MAX_STACK_TRACE_CHARS + 32
    }

    // ── 框架无关 Trace 传播出口（T2.2）────────────────────────

    def "injectTrace 与 extractTrace 以 W3C traceparent/tracestate 精确按调用节点串联多跳链路"() {
        given:
        Map<String, String> wireAB = [:]
        Map<String, String> wireBC = [:]
        String upstreamTraceState = "envoy=abc,congo=t61rcWkgMzE"

        expect: "无活动树时 currentTraceId 与 currentMessageId 均返回空串"
        NeoCat.currentTraceId() == ""
        NeoCat.currentMessageId() == ""

        when: "服务 A 接收外部网关的 W3C 头，创建根事务和出站调用，注入 W3C 头到 wireAB"
        NeoCat.extractTrace { key ->
            if (key == TraceHeaders.TRACEPARENT) return "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00"
            if (key == TraceHeaders.TRACESTATE) return upstreamTraceState
            return null
        }
        String traceIdInA
        String messageIdInA
        try (def txA = NeoCat.newTransaction("URL", "GET /checkout")) {
            traceIdInA = NeoCat.currentTraceId()
            messageIdInA = NeoCat.currentMessageId()
            try (def callAB = NeoCat.newRemoteCall("service-b", "HTTP", "POST /pay")) {
                NeoCat.injectTrace { k, v -> wireAB[k] = v }
            }
        }
        NeoCat.clearTrace()

        and: "服务 B 提取 wireAB，再注入 wireBC"
        NeoCat.extractTrace { key -> wireAB[key] }
        String traceIdBeforeRootB = NeoCat.currentTraceId()
        String messageIdBeforeRootB = NeoCat.currentMessageId()
        try (def txB = NeoCat.newTransaction("URL", "POST /pay")) {
            try (def callBC = NeoCat.newRemoteCall("service-c", "HTTP", "POST /ledger")) {
                NeoCat.injectTrace { k, v -> wireBC[k] = v }
            }
        }
        NeoCat.clearTrace()

        and: "服务 C 提取 wireBC"
        NeoCat.extractTrace { key -> wireBC[key] }
        try (def txC = NeoCat.newTransaction("URL", "POST /ledger")) {
            // 业务执行
        }
        NeoCat.clearTrace()
        NeoCat.awaitFlush(2000)

        then: "三棵树共享同一 W3C traceId，下游同时记录 callerNodeId 与直接来源 parentMessageId，并保序透传其他厂商 tracestate"
        NeoCat.currentTraceId() == ""
        NeoCat.currentMessageId() == ""
        sender.trees().size() == 3
        def treeA = sender.trees()[0]
        def treeB = sender.trees()[1]
        def treeC = sender.trees()[2]

        def callNodeAB = treeA.getNodes(1)
        def callNodeBC = treeB.getNodes(1)

        traceIdInA == "4bf92f3577b34da6a3ce929d0e0e4736"
        messageIdInA == treeA.messageId
        traceIdBeforeRootB == "4bf92f3577b34da6a3ce929d0e0e4736"
        messageIdBeforeRootB == ""

        wireAB[TraceHeaders.TRACEPARENT] == "00-4bf92f3577b34da6a3ce929d0e0e4736-${callNodeAB.nodeId}-00"
        wireAB[TraceHeaders.TRACESTATE] == "neocat=p:${treeA.messageId},${upstreamTraceState}"

        treeA.traceId == "4bf92f3577b34da6a3ce929d0e0e4736"
        treeA.callerNodeId == "00f067aa0ba902b7"
        treeA.parentMessageId == ""
        treeA.rootMessageId == ""

        treeB.traceId == "4bf92f3577b34da6a3ce929d0e0e4736"
        treeB.callerNodeId == callNodeAB.nodeId
        treeB.parentMessageId == treeA.messageId
        treeB.rootMessageId == ""

        treeC.traceId == "4bf92f3577b34da6a3ce929d0e0e4736"
        treeC.callerNodeId == callNodeBC.nodeId
        treeC.parentMessageId == treeB.messageId
        treeC.rootMessageId == ""
        wireBC[TraceHeaders.TRACESTATE] == "neocat=p:${treeB.messageId},${upstreamTraceState}"
    }

    def "NeoCat 入口服务发起多跳调用时，全链路透传入口 rootMessageId 且每一跳记录直接来源 parentMessageId"() {
        given:
        Map<String, String> wireAB = [:]
        Map<String, String> wireBC = [:]

        when: "服务 A 作为 NeoCat 入口树调用 B，B 再调用 C"
        try (def txA = NeoCat.newTransaction("URL", "POST /orders")) {
            try (def callAB = NeoCat.newRemoteCall("pay", "HTTP", "POST /pay")) {
                NeoCat.injectTrace { k, v -> wireAB[k] = v }
            }
        }
        NeoCat.clearTrace()

        NeoCat.extractTrace { key -> wireAB[key] }
        try (def txB = NeoCat.newTransaction("URL", "POST /pay")) {
            try (def callBC = NeoCat.newRemoteCall("ledger", "HTTP", "POST /ledger")) {
                NeoCat.injectTrace { k, v -> wireBC[k] = v }
            }
        }
        NeoCat.clearTrace()

        NeoCat.extractTrace { key -> wireBC[key] }
        try (def txC = NeoCat.newTransaction("URL", "POST /ledger")) {
            // 业务执行
        }
        NeoCat.clearTrace()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 3
        def treeA = sender.trees()[0]
        def treeB = sender.trees()[1]
        def treeC = sender.trees()[2]

        treeA.parentMessageId == ""
        treeA.rootMessageId == treeA.messageId
        wireAB[TraceHeaders.TRACESTATE] == "neocat=p:${treeA.messageId};r:${treeA.messageId}"

        treeB.parentMessageId == treeA.messageId
        treeB.rootMessageId == treeA.messageId
        wireBC[TraceHeaders.TRACESTATE] == "neocat=p:${treeB.messageId};r:${treeA.messageId}"

        treeC.parentMessageId == treeB.messageId
        treeC.rootMessageId == treeA.messageId
    }

    def "extractTrace 拒绝非法 traceparent 且丢弃旧 tracestate，异常回调均被安全吞掉"() {
        when: "非法的 traceparent 与旧 tracestate 一起被忽略"
        NeoCat.extractTrace { key ->
            if (key == TraceHeaders.TRACEPARENT) return "00-00000000000000000000000000000000-00f067aa0ba902b7-01"
            if (key == TraceHeaders.TRACESTATE) return "envoy=stale"
            return null
        }
        Map<String, String> outHeaders = [:]
        try (def tx = NeoCat.newTransaction("URL", "invalid-upstream")) {
            NeoCat.injectTrace { k, v -> outHeaders[k] = v }
        }
        NeoCat.clearTrace()

        and: "超长 header 被忽略"
        NeoCat.extractTrace { key -> "x" * 5000 }
        NeoCat.logEvent("business", "oversized-header", Event.SUCCESS)
        NeoCat.clearTrace()

        and: "回调抛异常与 null 参数不传播给业务"
        NeoCat.extractTrace(null)
        NeoCat.injectTrace(null)
        NeoCat.extractTrace { throw new RuntimeException("getter boom") }
        try (def tx = NeoCat.newTransaction("CALL", "safe")) {
            NeoCat.injectTrace { k, v -> throw new RuntimeException("setter boom") }
        }
        NeoCat.awaitFlush(2000)

        then:
        noExceptionThrown()
        sender.trees().size() == 3
        sender.trees()[0].callerNodeId == ""
        sender.trees()[0].parentMessageId == ""
        sender.trees()[0].rootMessageId == sender.trees()[0].messageId
        outHeaders[TraceHeaders.TRACESTATE] == "neocat=p:${sender.trees()[0].messageId};r:${sender.trees()[0].messageId}"
        !outHeaders[TraceHeaders.TRACESTATE].contains("envoy=stale")
        sender.trees()[1].callerNodeId == ""
        sender.trees()[1].parentMessageId == ""
        sender.trees()[1].rootMessageId == sender.trees()[1].messageId
    }
}
