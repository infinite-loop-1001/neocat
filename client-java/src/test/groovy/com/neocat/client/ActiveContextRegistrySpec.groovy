package com.neocat.client

import spock.lang.Specification

import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * T4.1：验证自研弱引用并发注册表（替代 Guava MapMaker.weakKeys()）的
 * 身份匹配、去重、移除、并发安全及 GC 自动回收语义。
 */
class ActiveContextRegistrySpec extends Specification {

    def "add/remove/snapshot 按对象身份精确匹配且不重复注册"() {
        given:
        def registry = new ActiveContextRegistry()
        def client = new NeoCatClient(ClientConfig.builder().queueCapacity(16).build(), "svc", "inst", new CollectingSender())
        def ctx1 = new TraceContext(client)
        def ctx2 = new TraceContext(client)

        when:
        registry.add(ctx1)
        registry.add(ctx1)
        registry.add(ctx2)
        registry.add(null)

        then:
        registry.snapshot().size() == 2
        registry.snapshot().contains(ctx1)
        registry.snapshot().contains(ctx2)

        when:
        def removedFirst = registry.remove(ctx1)
        def removedAgain = registry.remove(ctx1)
        def removedNull = registry.remove(null)

        then:
        removedFirst
        !removedAgain
        !removedNull
        registry.snapshot() == [ctx2]

        cleanup:
        client.shutdown(200)
    }

    def "不再被引用的 TraceContext 可被 GC 回收且自动清理过期桶项"() {
        given:
        def registry = new ActiveContextRegistry()
        def client = new NeoCatClient(ClientConfig.builder().queueCapacity(16).build(), "svc", "inst", new CollectingSender())
        def weakRef = registerEphemeral(registry, client)

        when: "提示 GC 回收无强引用的上下文并触发过期清理"
        def deadline = System.currentTimeMillis() + 5000L
        while (weakRef.get() != null && System.currentTimeMillis() < deadline) {
            System.gc()
            Thread.sleep(20)
        }
        // 给 ReferenceHandler 线程一点时间将 WeakKey 入队
        while (registry.rawSizeForTest() > 0 && System.currentTimeMillis() < deadline) {
            System.gc()
            Thread.sleep(20)
        }

        then:
        weakRef.get() == null
        registry.snapshot().isEmpty()
        registry.rawSizeForTest() == 0

        cleanup:
        client.shutdown(200)
    }

    def "多线程并发 add/remove/snapshot 不抛异常且最终状态干净"() {
        given:
        def registry = new ActiveContextRegistry()
        def client = new NeoCatClient(ClientConfig.builder().queueCapacity(16).build(), "svc", "inst", new CollectingSender())
        def threads = 8
        def iterations = 200
        def pool = Executors.newFixedThreadPool(threads)
        def start = new CountDownLatch(1)
        def done = new CountDownLatch(threads)
        def failure = new AtomicReference<Throwable>()

        when:
        threads.times {
            pool.submit {
                try {
                    start.await(5, TimeUnit.SECONDS)
                    iterations.times {
                        def ctx = new TraceContext(client)
                        registry.add(ctx)
                        if (it % 20 == 0) {
                            registry.snapshot()
                        }
                        assert registry.remove(ctx)
                    }
                } catch (Throwable error) {
                    failure.compareAndSet(null, error)
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        def completed = done.await(15, TimeUnit.SECONDS)

        then:
        completed
        failure.get() == null
        registry.snapshot().isEmpty()
        registry.rawSizeForTest() == 0

        cleanup:
        pool.shutdownNow()
        client.shutdown(200)
    }

    private static WeakReference<TraceContext> registerEphemeral(ActiveContextRegistry registry, NeoCatClient client) {
        def ctx = new TraceContext(client)
        registry.add(ctx)
        assert registry.rawSizeForTest() == 1
        return new WeakReference<>(ctx)
    }
}
