package com.neocat.client

import com.neocat.protocol.ingest.v1.Kind
import spock.lang.Specification

class TraceContextSpec extends Specification {

    CollectingSender sender = new CollectingSender()

    NeoCatClient core

    def setup() {
        def config = ClientConfig.builder().queueCapacity(100).flushIntervalMillis(5).build()
        NeoCat.init(config, 'service', 'instance', sender)
        core = NeoCat.core
    }

    def cleanup() {
        NeoCat.shutdown(1000)
    }

    def 'CAT context 持树和栈，事务持子消息，子结束不投递且根结束后重置复用 context'() {
        given:
        def context = TraceContext.current(core)
        def root = new Transaction(context, 'URL', 'root')
        def child = new Transaction(context, 'SQL', 'child')
        NeoCat.logEvent('business', 'child-event', '0')

        expect:
        context.messageTree.message.is(root)
        root.children == [child]
        child.children*.name() == ['child-event']

        when:
        child.complete()
        NeoCat.logEvent('business', 'root-event', '0')

        then:
        root.children*.name() == ['child', 'root-event']
        sender.trees().empty

        when:
        root.complete()
        core.awaitFlush(2000)

        then:
        context.messageTree == null
        root.children.empty
        child.children.empty
        TraceContext.ACTIVE.empty
        TraceContext.current(core).is(context)
        sender.trees()[0].nodesList*.name == ['root', 'child', 'child-event', 'root-event']
    }

    def '父提前完成时远程调用回退为不完整，迟到句柄不能回退同一 context 的新树'() {
        given:
        def root = new Transaction(TraceContext.current(core), 'URL', 'root')
        def remote = new Transaction(TraceContext.current(core), 'CALL', 'pay', 'payment', 'RPC')
        def originalContext = TraceContext.current(core)

        when:
        root.complete()
        remote.setStatus('late')
        def next = new Transaction(TraceContext.current(core), 'URL', 'next')
        remote.complete()
        NeoCat.logEvent('business', 'next-event', '0')
        next.complete()
        core.awaitFlush(2000)

        then:
        remote.completed
        remote.status == 'INCOMPLETE'
        TraceContext.current(core).is(originalContext)
        sender.trees().size() == 2
        def node = sender.trees()[0].getNodes(1)
        node.parentNodeId == sender.trees()[0].getNodes(0).nodeId
        node.status == 'INCOMPLETE'
        node.tagsMap['neocat.incomplete'] == 'true'
        node.remoteCall.downstreamService == 'payment'
        node.remoteCall.callType == 'RPC'
        node.remoteCall.status == 'INCOMPLETE'
        sender.trees()[1].nodesList*.name == ['next', 'next-event']
    }

    def '超限丢弃后 context 可开新树，未完成旧句柄不影响新树'() {
        given:
        def config = ClientConfig.builder().queueCapacity(100).maxNodesPerTree(1).flushIntervalMillis(5).build()
        NeoCat.init(config, 'service', 'instance', sender)
        core = NeoCat.core
        def root = new Transaction(TraceContext.current(core), 'URL', 'overflow')
        def context = TraceContext.current(core)

        when:
        NeoCat.logEvent('business', 'overflow-event', '0')
        def next = new Transaction(TraceContext.current(core), 'URL', 'next')
        root.complete()
        next.complete()
        core.awaitFlush(2000)

        then:
        TraceContext.current(core).is(context)
        core.dropped() == 1
        TraceContext.ACTIVE.empty
        sender.trees()*.nodesList*.name == [['next']]
    }

    def '无事务的 add 投递单节点树，context 重置后保留上游关联而每树 ID 独立'() {
        given:
        def upstreamTraceId = '4bf92f3577b34da6a3ce929d0e0e4736'
        def callerNodeId = '00f067aa0ba902b7'
        NeoCat.attachTrace(upstreamTraceId, callerNodeId)
        def context = TraceContext.current(core)

        when:
        NeoCat.logEvent('business', 'first', '0')
        NeoCat.logEvent('business', 'second', '0')
        core.awaitFlush(2000)

        then:
        TraceContext.current(core).is(context)
        context.messageTree == null
        TraceContext.ACTIVE.empty
        sender.trees()*.nodesCount == [1, 1]
        sender.trees()*.traceId == [upstreamTraceId, upstreamTraceId]
        sender.trees()*.callerNodeId == [callerNodeId, callerNodeId]
        sender.trees()*.messageId.toSet().size() == 2
    }

    def 'attachTrace 支持显式记录来源 parentMessageId 与入口 rootMessageId'() {
        given:
        def upstreamTraceId = '4bf92f3577b34da6a3ce929d0e0e4736'
        def callerNodeId = '00f067aa0ba902b7'
        def parentMsgId = "${upstreamTraceId}-1111111111111111"
        def rootMsgId = "${upstreamTraceId}-2222222222222222"

        when:
        NeoCat.attachTrace(upstreamTraceId, callerNodeId, parentMsgId, rootMsgId)
        try (def tx = NeoCat.newTransaction('URL', 'POST /downstream')) {
            // 业务执行
        }
        core.awaitFlush(2000)

        then:
        sender.trees().size() == 1
        def tree = sender.trees()[0]
        tree.traceId == upstreamTraceId
        tree.callerNodeId == callerNodeId
        tree.parentMessageId == parentMsgId
        tree.rootMessageId == rootMsgId
    }

    def '2000 层父先完成，回退、平铺及引用释放均不依赖递归'() {
        given:
        def transactions = (0..<2000).collect { new Transaction(TraceContext.current(core), 'CALL', "level-$it") }

        when:
        transactions.first().complete()
        core.awaitFlush(2000)

        then:
        sender.trees().size() == 1
        def nodes = sender.trees()[0].nodesList
        nodes.size() == 2000
        nodes[0].status == '0'
        (1..<2000).every { nodes[it].status == 'INCOMPLETE' && nodes[it].parentNodeId == nodes[it - 1].nodeId }
        transactions.every { it.completed && it.children.empty }
        TraceContext.current(core).messageTree == null
        TraceContext.ACTIVE.empty
    }

    def '投递序列化失败仍重置 context，后续树不被污染且不向业务抛异常'() {
        given:
        def root = new Transaction(TraceContext.current(core), 'URL', 'broken')
        NeoCat.logMetric('invalid-label', 1, [region: null])

        when:
        root.complete()

        then:
        noExceptionThrown()
        root.completed
        root.children.empty
        TraceContext.current(core).messageTree == null
        TraceContext.ACTIVE.empty

        when:
        new Transaction(TraceContext.current(core), 'URL', 'next').complete()
        core.awaitFlush(2000)

        then:
        sender.trees()*.nodesList*.name == [['next']]
    }
}
