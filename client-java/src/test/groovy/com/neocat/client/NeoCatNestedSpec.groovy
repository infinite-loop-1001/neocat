package com.neocat.client

import com.neocat.protocol.ingest.v1.Kind
import spock.lang.Specification

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NeoCatNestedSpec extends Specification {
    CollectingSender sender = new CollectingSender()

    def setup() {
        NeoCat.init(ClientConfig.builder().queueCapacity(100).serviceName('order').instanceId('node')
                .flushIntervalMillis(5).build(), sender)
    }

    def cleanup() {
        NeoCat.shutdown(1000)
    }

    def 'CAT start add end：子事务和事件跟随栈顶，根结束前不提交，父耗时包含子耗时'() {
        when:
        def outer = NeoCat.newTransaction('URL', '/orders')
        def inner = NeoCat.newTransaction('SQL', 'select')
        NeoCat.logEvent('business', 'sql-event', '0')
        inner.complete()
        NeoCat.logEvent('business', 'root-event', '0')
        NeoCat.awaitFlush(100)

        then:
        sender.trees().empty

        when:
        outer.complete()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 1
        def tree = sender.trees()[0]
        tree.nodesCount == 4
        tree.nodesList*.name == ['/orders', 'select', 'sql-event', 'root-event']
        def nodes = tree.nodesList
        nodes[0].parentNodeId == ''
        nodes[1].parentNodeId == nodes[0].nodeId
        nodes[2].parentNodeId == nodes[1].nodeId
        nodes[3].parentNodeId == nodes[0].nodeId
        nodes[0].durationMs >= nodes[1].durationMs
        tree.treeTimestamp == nodes*.timestamp.min()
        nodes[1].timestamp <= nodes[2].timestamp
    }

    def '三层事务、RemoteCall、Metric、Heartbeat 共享一棵树且兄弟关系正确'() {
        when:
        def a = NeoCat.newTransaction('URL', 'a')
        def b = NeoCat.newTransaction('CALL', 'b')
        def c = NeoCat.newTransaction('SQL', 'c')
        NeoCat.logMetric('m', 3, [:])
        c.complete()
        b.complete()
        def remote = NeoCat.newRemoteCall('payment', 'RPC', 'pay')
        NeoCat.logEvent('business', 'sent', '0')
        remote.complete()
        remote.complete()
        NeoCat.logHeartbeat([:])
        a.complete()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 1
        def n = sender.trees()[0].nodesList
        n*.name == ['a', 'b', 'c', 'm', 'pay', 'sent', 'jvm']
        n[2].parentNodeId == n[1].nodeId
        n[3].parentNodeId == n[2].nodeId
        n[4].parentNodeId == n[0].nodeId
        n[4].kind == Kind.TRANSACTION
        n[4].category == 'CALL'
        n[4].remoteCall.downstreamService == 'payment'
        n[5].parentNodeId == n[4].nodeId
        n[6].parentNodeId == n[0].nodeId
    }

    def '父事务先结束时回退栈，未结束后代标记不完整，旧句柄不能误关新树'() {
        when:
        def outer = NeoCat.newTransaction('URL', 'outer')
        def inner = NeoCat.newTransaction('SQL', 'inner')
        outer.complete()
        def next = NeoCat.newTransaction('URL', 'next')
        inner.complete()
        NeoCat.logEvent('business', 'next-event', '0')
        next.complete()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 2
        sender.trees()[0].getNodes(1).status == 'INCOMPLETE'
        sender.trees()[1].nodesList*.name == ['next', 'next-event']
    }

    def '异常只影响显式标记节点，不自动改变父事务成功状态'() {
        when:
        def outer = NeoCat.newTransaction('URL', 'outer')
        def inner = NeoCat.newTransaction('SQL', 'inner')
        inner.setStatus(new IllegalStateException('bad'))
        inner.complete()
        outer.complete()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees()[0].getNodes(0).status == '0'
        sender.trees()[0].getNodes(1).status == 'ERROR'
        sender.trees()[0].getNodes(1).exception.exceptionMessage == 'bad'
    }

    def 'clearTrace 丢弃未完成树并清理栈，迟到句柄不再发送'() {
        when:
        def abandoned = NeoCat.newTransaction('URL', 'abandoned')
        NeoCat.logEvent('business', 'lost', '0')
        NeoCat.clearTrace()
        NeoCat.newTransaction('URL', 'new').complete()
        abandoned.complete()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees()*.nodesList*.name == [['new']]
        NeoCat.dropped() == 1
    }

    def 'detachTrace 异步移交不污染新请求，旧根可以在其他线程完成'() {
        when:
        def async = NeoCat.newTransaction('URL', 'async')
        NeoCat.logEvent('business', 'child', '0')
        NeoCat.detachTrace()
        def next = NeoCat.newTransaction('URL', 'next')
        def worker = Thread.start { async.complete() }
        worker.join(2000)
        next.complete()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 2
        sender.trees().find { it.getNodes(0).name == 'async' }.nodesCount == 2
        sender.trees().find { it.getNodes(0).name == 'next' }.nodesCount == 1
    }

    def '并发线程分别构造本地树，不隐式继承事务栈'() {
        when:
        def root = NeoCat.newTransaction('URL', 'main')
        def worker = Thread.start {
            def other = NeoCat.newTransaction('URL', 'worker')
            NeoCat.logEvent('business', 'worker-event', '0')
            other.complete()
        }
        NeoCat.logEvent('business', 'main-event', '0')
        worker.join(2000)
        root.complete()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 2
        sender.trees().every { it.nodesCount == 2 && it.getNodes(1).parentNodeId == it.getNodes(0).nodeId }
    }

    def '活动树节点有界：超限整树丢弃，不发送悬空父节点'() {
        given:
        NeoCat.init(ClientConfig.builder().queueCapacity(100).serviceName('order').instanceId('node')
                .maxNodesPerTree(2).flushIntervalMillis(5).build(), sender)

        when:
        def tx = NeoCat.newTransaction('URL', 'root')
        NeoCat.logEvent('business', 'one', '0')
        NeoCat.logEvent('business', 'overflow', '0')
        tx.complete()
        NeoCat.logEvent('business', 'next', '0')
        NeoCat.awaitFlush(2000)

        then:
        NeoCat.dropped() == 1
        sender.trees()*.nodesList*.name == [['next']]
    }

    def '停机释放其他线程和已解绑的未完成树，迟到 complete 不再发送'() {
        given:
        def created = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        NeoCatClient original = NeoCat.core
        def worker = Thread.start {
            def unfinished = NeoCat.newTransaction('URL', 'worker-unfinished')
            NeoCat.logEvent('business', 'worker-event', '0')
            created.countDown()
            release.await(5, TimeUnit.SECONDS)
            unfinished.complete()
        }

        when:
        assert created.await(2, TimeUnit.SECONDS)
        def detached = NeoCat.newTransaction('URL', 'detached')
        NeoCat.detachTrace()
        NeoCat.shutdown(1000)
        release.countDown()
        worker.join(2000)
        detached.complete()

        then:
        !worker.alive
        TraceContext.ACTIVE.empty
        original.dropped() == 2
        sender.trees().empty

        cleanup:
        release.countDown()
        worker.join(2000)
    }

    def '节点超限与迟到句柄都不向业务抛异常，不留下活动树'() {
        given: '极小的节点上限使每次打点都触发上限判断'
        NeoCat.init(ClientConfig.builder().queueCapacity(10).serviceName('s').instanceId('i')
                .maxNodesPerTree(1).flushIntervalMillis(5).sendTimeoutMillis(100).build(), sender)

        when:
        def root = NeoCat.newTransaction('URL', 'noop')
        NeoCat.logEvent('business', 'overflow', '0')
        NeoCat.newRemoteCall('pay', 'RPC', 'noop').complete()
        root.complete()

        then: '超限与迟到句柄都不抛异常，也不留下活动树'
        noExceptionThrown()
        TraceContext.ACTIVE.empty
        sender.trees().empty
    }

    def '2000 层递归事务构树与完成都不依赖 Java 递归栈'() {
        when:
        def transactions = (0..<2000).collect { NeoCat.newTransaction('CALL', "level-$it") }
        transactions.reverseEach { it.complete() }
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 1
        def nodes = sender.trees()[0].nodesList
        nodes.size() == 2000
        (1..<2000).every { nodes[it].parentNodeId == nodes[it - 1].nodeId }
    }

    def '上游关联在根创建时固定，而不是在根完成时取后续上下文'() {
        given:
        def trace1 = '4bf92f3577b34da6a3ce929d0e0e4736'
        def caller1 = '00f067aa0ba902b7'
        def trace2 = '99f92f3577b34da6a3ce929d0e0e4736'
        def caller2 = 'b7ad6b7169203331'

        when:
        NeoCat.attachTrace(trace1, caller1)
        def outer = NeoCat.newTransaction('URL', 'root')
        NeoCat.attachTrace(trace2, caller2)
        NeoCat.newTransaction('SQL', 'child').complete()
        outer.complete()
        NeoCat.awaitFlush(2000)

        then:
        sender.trees()[0].traceId == trace1
        sender.trees()[0].callerNodeId == caller1
        sender.trees()[0].nodesCount == 2
    }
}
