package com.neocat.spring.kafka

import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import com.neocat.client.TraceHeaders
import com.neocat.client.Transaction
import com.neocat.spring.NeoCatSdkConfiguration
import com.neocat.spring.TestIngestDecoder
import org.apache.kafka.clients.consumer.Consumer
import org.apache.kafka.clients.consumer.ConsumerGroupMetadata
import org.apache.kafka.clients.consumer.ConsumerRecord
import org.apache.kafka.clients.producer.Producer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.record.TimestampType
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory
import org.springframework.kafka.core.DefaultKafkaProducerFactory
import org.springframework.kafka.core.ProducerFactory
import org.springframework.kafka.listener.CompositeRecordInterceptor
import org.springframework.kafka.listener.RecordInterceptor
import spock.lang.Specification

import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Kafka 自动插桩测试（T3.6：Producer / Consumer / Latency 与 topic:group 维度）。
 */
class NeoCatKafkaSpec extends Specification {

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

    def "Kafka 生产与消费解耦不串联 Trace，仅传递 SendTime 并按 topic:group 记录 Consumer 与 Latency"() {
        given:
        ProducerRecord<String, String> captured = null
        def rawProducer = Stub(Producer) {
            send(_ as ProducerRecord) >> { ProducerRecord rec ->
                captured = rec
                return CompletableFuture.completedFuture(
                        new RecordMetadata(new TopicPartition("orders", 2), 0L, 0, 0L, 0, 0))
            }
        }
        def wrappedProducer = NeoCatKafkaProducerProxy.wrap(rawProducer)
        def consumer = Stub(Consumer) {
            groupMetadata() >> new ConsumerGroupMetadata("billing-group")
        }
        def interceptor = new NeoCatKafkaRecordInterceptor<String, String>()

        when: "1. 生产端发送消息"
        try (def root = NeoCat.newTransaction("URL", "POST /orders")) {
            wrappedProducer.send(new ProducerRecord<>("orders", "k1", "v1"))
        }
        NeoCat.clearTrace()

        and: "模拟 500ms 队列积压后消费端消费"
        long fiveHundredMsAgo = System.currentTimeMillis() - 500L
        def consumeHeaders = new RecordHeaders()
        captured.headers().each { h -> consumeHeaders.add(h.key(), h.value()) }
        consumeHeaders.remove(TraceHeaders.SEND_TIME)
        consumeHeaders.add(TraceHeaders.SEND_TIME, Long.toString(fiveHundredMsAgo).getBytes(StandardCharsets.UTF_8))

        def consumerRecord = new ConsumerRecord<String, String>(
                "orders", 2, 100L, -1L, TimestampType.NO_TIMESTAMP_TYPE, 0, 0, "k1", "v1", consumeHeaders, Optional.empty())
        interceptor.intercept(consumerRecord, consumer)
        interceptor.afterRecord(consumerRecord, consumer)

        then: "生产端：不注入 traceparent，仅有 URL + Kafka.Producer(orders)"
        NeoCat.currentTraceId() == ""
        captured.headers().lastHeader(TraceHeaders.TRACEPARENT) == null
        def list = trees()
        list.size() == 2

        def producerTree = list[0]
        def producerNode = producerTree.getNodes(1)
        producerNode.kind == TestIngestDecoder.kind('TRANSACTION')
        producerNode.category == "Kafka.Producer"
        producerNode.name == "orders"
        producerNode.tagsMap["mq.topic"] == "orders"

        and: "消费端：开启独立新 Trace（不与生产端串联），且 Consumer 与 Latency 均为 orders:billing-group"
        def consumerTree = list[1]
        consumerTree.traceId != producerTree.traceId
        consumerTree.callerNodeId == ""
        consumerTree.parentMessageId == ""
        consumerTree.nodesCount == 2

        def consumerNode = consumerTree.getNodes(0)
        consumerNode.kind == TestIngestDecoder.kind('TRANSACTION')
        consumerNode.category == "Kafka.Consumer"
        consumerNode.name == "orders:billing-group"
        consumerNode.tagsMap["mq.topic"] == "orders"
        consumerNode.tagsMap["mq.group"] == "billing-group"
        consumerNode.tagsMap["mq.partition"] == "2"

        def latencyNode = consumerTree.getNodes(1)
        latencyNode.kind == TestIngestDecoder.kind('TRANSACTION')
        latencyNode.category == "Kafka.Latency"
        latencyNode.name == "orders:billing-group"
        latencyNode.durationMs >= 450L
    }

    def "无消费组时回退为 topic，消费异常置失败且 afterRecord 清理线程上下文"() {
        given:
        def interceptor = new NeoCatKafkaRecordInterceptor<String, String>()
        def headers = new RecordHeaders()
        headers.add(TraceHeaders.TRACEPARENT, "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01".getBytes(StandardCharsets.UTF_8))
        def record = new ConsumerRecord<String, String>(
                "audit", 0, 1L, System.currentTimeMillis() + 5000L, TimestampType.CREATE_TIME, 0, 0,
                "k", "v", headers, Optional.empty())

        when: "无 group 且时钟超前（测试延迟钳位到 0）"
        interceptor.intercept(record, null)
        interceptor.failure(record, new IllegalStateException("consume boom"), null)
        interceptor.afterRecord(record, null)

        then:
        NeoCat.currentTraceId() == ""
        def list = trees()
        list.size() == 1
        list[0].getNodes(0).name == "audit"
        list[0].getNodes(0).status == Transaction.FAILURE
        list[0].getNodes(0).exception.exceptionName == IllegalStateException.name
        list[0].getNodes(1).category == "Kafka.Latency"
        list[0].getNodes(1).name == "audit"
        list[0].getNodes(1).durationMs == 0L
    }

    def "自动装配默认给 ProducerFactory 添加后处理器，关闭开关后不添加"() {
        given:
        def runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatKafkaConfiguration))
                .withBean(ProducerFactory, { new DefaultKafkaProducerFactory<>([:]) })

        expect:
        runner.run { context ->
            assert !context.getBean(ProducerFactory).getPostProcessors().isEmpty()
        }
        runner.withPropertyValues("neocat.instrumentation.kafka.enabled=false").run { context ->
            assert context.getBean(ProducerFactory).getPostProcessors().isEmpty()
        }
    }

    def "已有 RecordInterceptor 与 NeoCat 合成执行，重复装配不再套一层"() {
        given:
        def calls = []
        RecordInterceptor<String, String> user = new RecordInterceptor<String, String>() {
            @Override
            ConsumerRecord<String, String> intercept(ConsumerRecord<String, String> record, Consumer<String, String> consumer) {
                calls << record.topic()
                return record
            }
        }
        def factory = new ConcurrentKafkaListenerContainerFactory<String, String>()
        factory.containerProperties.groupId = "billing-group"
        factory.setRecordInterceptor(user)
        def bpp = new NeoCatKafkaBeanPostProcessor()

        when:
        bpp.postProcessAfterInitialization(factory, "kafkaFactory")
        def installed = readField(factory, "recordInterceptor")
        def record = new ConsumerRecord<String, String>(
                "orders", 0, 1L, System.currentTimeMillis(), TimestampType.CREATE_TIME, 0, 0,
                "k", "v", new RecordHeaders(), Optional.empty())
        installed.intercept(record, null)
        installed.afterRecord(record, null)
        bpp.postProcessAfterInitialization(factory, "kafkaFactory")

        then:
        installed instanceof CompositeRecordInterceptor
        calls == ["orders"]
        readField(factory, "recordInterceptor").is(installed)
        def list = trees()
        list.size() == 1
        list[0].getNodes(0).category == "Kafka.Consumer"
        list[0].getNodes(0).name == "orders:billing-group"
        NeoCat.currentTraceId() == ""
    }

    def "监听容器没有业务拦截器时直接安装 NeoCat"() {
        given:
        def factory = new ConcurrentKafkaListenerContainerFactory<String, String>()

        when:
        new NeoCatKafkaBeanPostProcessor().postProcessAfterInitialization(factory, "kafkaFactory")

        then:
        readField(factory, "recordInterceptor") instanceof NeoCatKafkaRecordInterceptor
    }

    private static Object readField(Object target, String name) {
        Class<?> type = target.class
        while (type != null) {
            try {
                def field = type.getDeclaredField(name)
                field.accessible = true
                return field.get(target)
            } catch (NoSuchFieldException ignored) {
                type = type.superclass
            }
        }
        throw new NoSuchFieldException(name)
    }
}
