package com.neocat.client

import spock.lang.Specification

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class NeoCatStaticLifecycleSpec extends Specification {

    CollectingSender sender

    def setup() {
        sender = new CollectingSender()
        NeoCat.init(config(), sender)
    }

    def cleanup() {
        NeoCat.clearTrace()
        NeoCat.shutdown(1000)
    }

    private static ClientConfig config(String service = 'neocat') {
        ClientConfig.builder().queueCapacity(1000).serviceName(service).instanceId('node-1')
                .flushIntervalMillis(10).build()
    }

    def "重复初始化 flush 旧客户端，旧句柄不能发送到新客户端"() {
        given:
        NeoCat.logEvent('business', 'old-event', '0')
        def old = NeoCat.newTransaction('URL', 'old-handle')
        def replacement = new CollectingSender()

        when:
        NeoCat.init(config('replacement'), replacement)
        old.complete()
        NeoCat.logMetric('replacement.metric', 42d, [source: 'static'])
        NeoCat.awaitFlush(2000)

        then:
        sender.trees()*.getNodes(0)*.name == ['old-event']
        replacement.trees()*.serviceName == ['replacement']
        replacement.trees()*.getNodes(0)*.name == ['replacement.metric']
    }

    def "ThreadLocal trace 不串线程且 clearTrace 清理线程池关联"() {
        given:
        def mainTrace = '4bf92f3577b34da6a3ce929d0e0e4736'
        def mainCaller = '00f067aa0ba902b7'
        def workerTrace = '9af92f3577b34da6a3ce929d0e0e4736'
        def workerCaller = 'b7ad6b7169203331'
        def ready = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        def failure = new AtomicReference<Throwable>()
        NeoCat.attachTrace(mainTrace, mainCaller)
        def worker = Thread.start {
            try {
                NeoCat.attachTrace(workerTrace, workerCaller)
                ready.countDown()
                assert release.await(5, TimeUnit.SECONDS)
                NeoCat.logEvent('business', 'worker', '0')
                NeoCat.clearTrace()
                NeoCat.logEvent('business', 'worker-clean', '0')
            } catch (Throwable error) {
                failure.set(error)
            } finally {
                NeoCat.clearTrace()
            }
        }

        when:
        assert ready.await(5, TimeUnit.SECONDS)
        NeoCat.logEvent('business', 'main', '0')
        release.countDown()
        worker.join(5000)
        NeoCat.clearTrace()
        NeoCat.logEvent('business', 'main-clean', '0')
        NeoCat.awaitFlush(2000)

        then:
        !worker.alive
        failure.get() == null
        def trees = sender.trees().collectEntries { [(it.getNodes(0).name): it] }
        trees.main.traceId == mainTrace
        trees.main.callerNodeId == mainCaller
        trees.worker.traceId == workerTrace
        trees.worker.callerNodeId == workerCaller
        trees['main-clean'].parentMessageId == ''
        trees['main-clean'].callerNodeId == ''
        trees['main-clean'].traceId != mainTrace
        trees['worker-clean'].parentMessageId == ''
        trees['worker-clean'].callerNodeId == ''
        trees['worker-clean'].traceId != workerTrace

        cleanup:
        release.countDown()
        worker.join(5000)
    }

    def "shutdown 零超时立即返回且后续全部静态记录不复活客户端"() {
        when:
        long start = System.nanoTime()
        NeoCat.shutdown(0)
        long elapsed = System.nanoTime() - start
        NeoCat.newTransaction('URL', 'late').complete()
        NeoCat.newRemoteCall('downstream', 'RPC', 'late').complete()
        NeoCat.logEvent('business', 'late', '0')
        NeoCat.logMetric('late', 1d, [:])
        NeoCat.logHeartbeat([:])
        NeoCat.logJvmHeartbeat()
        NeoCat.shutdown(0)

        then:
        elapsed < TimeUnit.SECONDS.toNanos(1)
        !NeoCat.enabled()
        sender.trees().isEmpty()
    }

    def "静态记录参数构造失败不传播到业务"() {
        when:
        NeoCat.logMetric(null, 1d, [label: null])
        NeoCat.newTransaction(null, null).complete()
        NeoCat.logEvent(null, null, null)
        NeoCat.awaitFlush(2000)

        then:
        noExceptionThrown()
        sender.trees().size() == 2
    }
}
