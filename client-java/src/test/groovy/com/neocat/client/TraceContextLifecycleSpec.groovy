package com.neocat.client

import spock.lang.Specification

class TraceContextLifecycleSpec extends Specification {

    CollectingSender sender = new CollectingSender()

    ClientConfig config = ClientConfig.builder().queueCapacity(100).flushIntervalMillis(5).build()

    NeoCatClient client

    def setup() {
        NeoCat.init(config, 'service', 'instance', sender)
        client = NeoCat.core
    }

    def cleanup() {
        NeoCat.shutdown(1000)
    }

    def '发送客户端不依赖 Context，仅接受完整协议树'() {
        expect:
        client.class.declaredFields.every { !(it.type in [TraceContext, ThreadLocal]) }
        client.class.declaredMethods.every { method ->
            method.returnType != TraceContext &&
                    method.parameterTypes.every { it != TraceContext }
        }

        when:
        def tree = new LocalMessageTree('service', 'instance', '4bf92f3577b34da6a3ce929d0e0e4736', 'message', 'message', '')
        tree.setMessage(AtomicMessage.event('business', 'standalone', '0'))
        client.offer(tree.toProtocol())
        client.awaitFlush(2000)

        then:
        sender.trees()*.nodesList*.name == [['standalone']]
        TraceContext.ACTIVE.empty
    }

    def '惰性创建并复用线程 Context，detach 后创建独立 Context 而旧句柄仍能完成'() {
        given:
        assert TraceContext.LOCAL.get() == null
        def original = TraceContext.current(client)
        def detached = new Transaction(original, 'URL', 'detached')

        expect:
        TraceContext.current(client).is(original)

        when:
        TraceContext.detach()
        def next = TraceContext.current(client)
        new Transaction(next, 'URL', 'next').complete()
        detached.complete()
        client.awaitFlush(2000)

        then:
        !next.is(original)
        sender.trees()*.nodesList*.name == [['next'], ['detached']]
        TraceContext.ACTIVE.empty
    }

    def '重初始化丢弃旧 Context，旧句柄不会投递到新客户端或污染新树'() {
        given:
        NeoCat.init(config, 'old-service', 'old-instance', sender)
        def previous = NeoCat.core
        def oldContext = TraceContext.current(previous)
        def unfinished = NeoCat.newTransaction('URL', 'old')
        def replacementSender = new CollectingSender()

        when:
        NeoCat.init(config, 'new-service', 'new-instance', replacementSender)
        def next = NeoCat.newTransaction('URL', 'new')
        unfinished.complete()
        NeoCat.logEvent('business', 'new-event', '0')
        next.complete()
        NeoCat.awaitFlush(2000)

        then:
        TraceContext.current(previous) == null
        oldContext.messageTree == null
        TraceContext.ACTIVE.empty
        previous.dropped() == 1
        sender.trees().empty
        replacementSender.trees()*.serviceName == ['new-service']
        replacementSender.trees()*.nodesList*.name == [['new', 'new-event']]

        cleanup:
        NeoCat.shutdown(1000)
    }
}
