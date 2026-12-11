package com.neocat.client

import com.neocat.protocol.ingest.v1.IngestRequest
import spock.lang.Specification

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * T4.2 发布前守门基准测试：高并发入队吞吐与满队列非阻塞降级会计一致性。
 *
 * <p>离线无网络运行；验证多线程持续打点及发送端背压阻塞下：
 * <ol>
 *   <li>业务线程零异常、快速返回（非阻塞降级）；</li>
 *   <li>{@code offeredTrees + droppedQueueFull == totalCompletedTrees} 无漏算重算；</li>
 *   <li>发送端正常吞吐下，无锁 {@link NeoCatStats} 计数准确且全部批次完整送达。</li>
 * </ol>
 */
class NeoCatConcurrencyBenchmarkSpec extends Specification {

    def cleanup() {
        NeoCat.shutdown(500)
    }

    def "高并发正常吞吐下多线程打点零丢失且统计守恒"() {
        given:
        def receivedTrees = new AtomicLong()
        def receivedBatches = new AtomicLong()
        def fastSender = new MessageSender() {
            @Override
            void send(byte[] payload) {
                def request = IngestRequest.parseFrom(payload)
                receivedBatches.incrementAndGet()
                receivedTrees.addAndGet(request.treesCount)
            }
        }
        def config = ClientConfig.builder()
                .queueCapacity(20_000)
                .batchSize(200)
                .flushIntervalMillis(20L)
                .build()
        NeoCat.init(config, "bench-svc", "10.0.0.1", fastSender)

        def threads = 8
        def perThread = 1_000
        def expectedTrees = (long) threads * perThread
        def pool = Executors.newFixedThreadPool(threads)
        def start = new CountDownLatch(1)
        def done = new CountDownLatch(threads)
        def failure = new AtomicReference<Throwable>()

        when:
        def startNanos = System.nanoTime()
        threads.times { tid ->
            pool.submit {
                try {
                    start.await(5, TimeUnit.SECONDS)
                    perThread.times { seq ->
                        try (def tx = NeoCat.newTransaction("URL", "GET /bench")) {
                            tx.addTag("thread", Integer.toString(tid))
                            NeoCat.logEvent("SQL", "SELECT 1", Event.SUCCESS)
                        }
                    }
                } catch (Throwable error) {
                    failure.compareAndSet(null, error)
                } finally {
                    NeoCat.clearTrace()
                    done.countDown()
                }
            }
        }
        start.countDown()
        def finished = done.await(15, TimeUnit.SECONDS)
        def enqueueMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        def flushed = NeoCat.awaitFlush(10_000)
        def stats = NeoCat.stats()

        then:
        finished
        flushed
        failure.get() == null
        enqueueMillis < 10_000L
        stats.offeredTrees + stats.droppedQueueFull == expectedTrees
        stats.sentTrees == stats.offeredTrees
        receivedTrees.get() == stats.sentTrees
        receivedBatches.get() == stats.sentBatches
        stats.sendFailures == 0L

        cleanup:
        pool.shutdownNow()
    }

    def "满队列背压降级下业务线程零阻塞且丢弃会计精确守恒"() {
        given: "极小队列 + 故意慢速发送器，制造稳定满队列背压"
        def slowSender = new MessageSender() {
            @Override
            void send(byte[] payload) {
                try {
                    Thread.sleep(80)
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        def config = ClientConfig.builder()
                .queueCapacity(32)
                .batchSize(16)
                .flushIntervalMillis(20L)
                .build()
        NeoCat.init(config, "bench-svc", "10.0.0.1", slowSender)

        def threads = 8
        def perThread = 1_500
        def totalCalls = (long) threads * perThread
        def pool = Executors.newFixedThreadPool(threads)
        def start = new CountDownLatch(1)
        def done = new CountDownLatch(threads)
        def failure = new AtomicReference<Throwable>()

        when:
        def startNanos = System.nanoTime()
        threads.times {
            pool.submit {
                try {
                    start.await(5, TimeUnit.SECONDS)
                    perThread.times {
                        NeoCat.logEvent("business", "burst", Event.SUCCESS)
                    }
                } catch (Throwable error) {
                    failure.compareAndSet(null, error)
                } finally {
                    NeoCat.clearTrace()
                    done.countDown()
                }
            }
        }
        start.countDown()
        def finished = done.await(10, TimeUnit.SECONDS)
        def elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        def stats = NeoCat.stats()

        then: "12000 次满队列打点快速非阻塞返回，丢弃计数精确守恒"
        finished
        failure.get() == null
        elapsedMillis < 3_000L
        stats.droppedQueueFull > 0L
        stats.offeredTrees + stats.droppedQueueFull == totalCalls
        NeoCat.dropped() >= stats.droppedQueueFull

        cleanup:
        pool.shutdownNow()
    }
}
