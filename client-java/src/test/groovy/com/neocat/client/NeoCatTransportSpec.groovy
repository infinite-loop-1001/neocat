package com.neocat.client

import com.neocat.protocol.ingest.v1.IngestRequest
import com.neocat.protocol.ingest.v1.MessageTree
import com.neocat.protocol.ingest.v1.Status
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * 迭代 1 传输引擎与自观测契约：
 * - 双触发刷新（满 batchSize 立即唤醒，不受大 flushInterval 阻塞）
 * - 树数（≤200）与字节数（≤maxBatchBytes）双维度切批（含停机 flushRemaining）
 * - 单树超限跳过不阻塞后续树
 * - 无锁自观测 NeoCat.stats()、脱敏摘要与时间窗限流日志
 * - 清理零引用的旧公开类型 RemoteCall / Record
 */
class NeoCatTransportSpec extends Specification {

    def cleanup() {
        NeoCat.shutdown(300)
    }

    def "达到 batchSize 时立即唤醒并连续 drain，不受大 flushInterval 阻塞"() {
        given:
        def sender = new CollectingSender()
        def config = ClientConfig.builder()
                .queueCapacity(1000)
                .batchSize(10)
                .flushIntervalMillis(60_000L)
                .build()
        NeoCat.init(config, "order", "10.0.0.8", sender)

        when: "写入 30 棵树（3 个完整批次），即使刷新间隔 60 秒也应迅速发完"
        def startNanos = System.nanoTime()
        30.times { NeoCat.logEvent("business", "evt-$it", Event.SUCCESS) }
        def flushed = NeoCat.awaitFlush(3000)
        def elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000

        then:
        flushed
        elapsedMillis < 3000
        sender.trees().size() == 30
        NeoCat.stats().sentTrees == 30L
        NeoCat.stats().sentBatches >= 3L
    }

    def "batchSize 超过协议硬上限 200 时，停机 flushRemaining 也按 200 棵切批"() {
        given:
        def sender = new CollectingSender()
        def config = ClientConfig.builder()
                .queueCapacity(1000)
                .batchSize(500)
                .flushIntervalMillis(60_000L)
                .build()
        NeoCat.init(config, "order", "10.0.0.8", sender)

        when: "写入 250 棵树后直接停机"
        250.times { NeoCat.logEvent("business", "e-$it", Event.SUCCESS) }
        NeoCat.shutdown(3000)

        then: "每批树数不超过 200，总数完整送达"
        sender.requests().size() >= 2
        sender.requests().every { it.treesCount <= ClientConfig.MAX_TREES_PER_BATCH }
        sender.trees().size() == 250
    }

    def "按序列化字节上限 maxBatchBytes 自动切批，停机阶段同样生效"() {
        given:
        def payloads = new CopyOnWriteArrayList<byte[]>()
        def sender = new MessageSender() {
            @Override
            void send(byte[] payload) {
                payloads << payload
            }
        }
        int limit = 400
        def config = ClientConfig.builder()
                .queueCapacity(1000)
                .batchSize(100)
                .maxBatchBytes(limit)
                .flushIntervalMillis(60_000L)
                .build()
        NeoCat.init(config, "order", "10.0.0.8", sender)

        when: "每棵树约 120 字节，写 10 棵后停机"
        10.times { NeoCat.logEvent("business", "event-name-${it}-padding-0123456789", Event.SUCCESS) }
        NeoCat.shutdown(3000)

        then: "拆分为多批且每批字节严格不超过上限"
        payloads.size() >= 3
        payloads.every { it.length <= limit }
        def totalTrees = payloads.collect { IngestRequest.parseFrom(it).treesCount }.sum()
        totalTrees == 10
    }

    def "单棵消息树超过 maxBatchBytes 时单独丢弃计数，不阻塞后续正常树"() {
        given:
        def sender = new CollectingSender()
        def config = ClientConfig.builder()
                .queueCapacity(100)
                .batchSize(10)
                .maxBatchBytes(250)
                .flushIntervalMillis(20L)
                .build()
        NeoCat.init(config, "order", "10.0.0.8", sender)

        when: "先放一棵超大树，再放一棵正常树"
        NeoCat.logEvent("business", "x" * 400, Event.SUCCESS)
        NeoCat.logEvent("business", "ok-event", Event.SUCCESS)
        NeoCat.awaitFlush(2000)

        then:
        sender.trees().size() == 1
        sender.trees()[0].getNodes(0).name == "ok-event"
        def stats = NeoCat.stats()
        stats.droppedTreeOverflow == 1L
        stats.totalDropped == 1L
        NeoCat.dropped() == 1L
        stats.lastErrorSummary.contains("超过批次字节上限")
    }

    def "NeoCat.stats 分别统计节点超限、放弃未完成树、服务端丢弃与拒绝"() {
        given:
        def mode = new AtomicInteger(0)
        def detailedSender = new DetailedMessageSender() {
            @Override
            void send(byte[] payload) {
                sendDetailed(payload)
            }

            @Override
            SendResult sendDetailed(byte[] payload) {
                int step = mode.getAndIncrement()
                if (step == 0) {
                    return new SendResult(202, Status.DROPPED, "QUEUE_FULL", 0, 0, 2, 0, "队列满")
                }
                throw new IngestSendException(401, Status.REJECTED, "20001", "上报被拒绝：HTTP 401 (status=REJECTED, code=20001)")
            }
        }
        def config = ClientConfig.builder()
                .queueCapacity(100)
                .maxNodesPerTree(2)
                .batchSize(1)
                .flushIntervalMillis(20L)
                .build()
        NeoCat.init(config, "order", "10.0.0.8", detailedSender)

        when: "1. 触发节点超限；2. 触发 clearTrace 放弃；3. 触发一次服务端 DROPPED 与一次 401 REJECTED"
        def overflowTx = NeoCat.newTransaction("URL", "overflow")
        NeoCat.logEvent("business", "n1", Event.SUCCESS)
        NeoCat.logEvent("business", "n2", Event.SUCCESS) // 第 3 个节点触发超限丢弃
        overflowTx.complete()

        NeoCat.newTransaction("URL", "abandoned")
        NeoCat.clearTrace()

        NeoCat.logEvent("business", "server-dropped", Event.SUCCESS)
        NeoCat.awaitFlush(2000)

        NeoCat.logEvent("business", "rejected-401", Event.SUCCESS)
        NeoCat.awaitFlush(2000)

        then:
        def stats = NeoCat.stats()
        stats.droppedTreeOverflow == 1L
        stats.abandonedTrees == 1L
        stats.offeredTrees == 2L
        stats.sentBatches == 1L
        stats.sentTrees == 1L
        stats.serverDroppedTrees == 2L
        stats.sendFailures == 1L
        stats.rejectedBatches == 1L
        stats.lastSuccessEpochMs > 0L
        stats.lastErrorSummary.contains("401")
        stats.lastErrorSummary.contains("20001")
        NeoCat.dropped() == stats.totalDropped
    }

    def "失败摘要与限流日志脱敏不泄露 token，窗口内限流输出且恢复时输出 INFO"() {
        given:
        def records = new CopyOnWriteArrayList<LogRecord>()
        def handler = new Handler() {
            @Override
            void publish(LogRecord record) {
                records << record
            }

            @Override
            void flush() {
            }

            @Override
            void close() {
            }
        }
        Logger logger = Logger.getLogger(NeoCatClient.name)
        logger.addHandler(handler)

        def fail = new AtomicBoolean(true)
        def sender = new MessageSender() {
            @Override
            void send(byte[] payload) {
                if (fail.get()) {
                    throw new IllegalStateException("upstream failed with super-secret-token-999")
                }
            }
        }
        def config = ClientConfig.builder()
                .queueCapacity(100)
                .batchSize(1)
                .flushIntervalMillis(10L)
                .token("super-secret-token-999")
                .build()
        def client = new NeoCatClient(config, "order", "10.0.0.8", sender, 60_000L)

        when: "在 60 秒窗口内连续失败 5 批，随后恢复成功 1 批"
        5.times {
            client.offer(MessageTree.newBuilder().setMessageId("m-$it").build())
            client.awaitFlush(1000)
        }
        fail.set(false)
        client.offer(MessageTree.newBuilder().setMessageId("m-ok").build())
        client.awaitFlush(1000)

        then: "失败摘要与日志均不含 token，且 5 次失败只输出 1 条 WARN，恢复输出 1 条 INFO"
        !client.stats().lastErrorSummary.contains("super-secret-token-999")
        client.stats().lastErrorSummary.contains("***")
        client.stats().sendFailures == 5L
        client.stats().sentBatches == 1L

        def warns = records.findAll { it.level == Level.WARNING && it.message.contains("NeoCat 上报异常") }
        def infos = records.findAll { it.level == Level.INFO && it.message.contains("NeoCat 上报已恢复正常") }
        warns.size() == 1
        !warns[0].message.contains("super-secret-token-999")
        infos.size() == 1

        cleanup:
        client.shutdown(300)
        logger.removeHandler(handler)
    }

    def "已移除零引用的旧公开类型 RemoteCall 与 Record"() {
        expect:
        NeoCat.classLoader.getResource("com/neocat/client/RemoteCall.class") == null
        NeoCat.classLoader.getResource("com/neocat/client/Record.class") == null
    }
}
