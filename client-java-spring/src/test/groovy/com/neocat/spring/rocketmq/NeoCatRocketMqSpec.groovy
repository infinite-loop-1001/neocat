package com.neocat.spring.rocketmq

import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import com.neocat.client.TraceHeaders
import com.neocat.client.Transaction
import com.neocat.spring.NeoCatSdkConfiguration
import com.neocat.spring.TestIngestDecoder
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer
import org.apache.rocketmq.client.hook.ConsumeMessageContext
import org.apache.rocketmq.client.hook.SendMessageContext
import org.apache.rocketmq.client.producer.DefaultMQProducer
import org.apache.rocketmq.client.producer.SendResult
import org.apache.rocketmq.client.producer.SendStatus
import org.apache.rocketmq.common.message.Message
import org.apache.rocketmq.common.message.MessageExt
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList

/**
 * RocketMQ 自动插桩测试（T3.7：Producer / Consumer / Latency 与 topic:group 维度）。
 */
class NeoCatRocketMqSpec extends Specification {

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

    def "RocketMQ 收发钩子透传 Trace 与 SendTime，按 topic:group 记 Consumer 与 Latency 且不发 REMOTE_CALL"() {
        given:
        def sendHook = new NeoCatRocketMqSendHook()
        def consumeHook = new NeoCatRocketMqConsumeHook()
        def outbound = new Message("orders", "payload".bytes)

        when: "1. 发送端钩子"
        try (def root = NeoCat.newTransaction("URL", "POST /orders")) {
            def sendCtx = new SendMessageContext()
            sendCtx.setProducerGroup("order-producer-group")
            sendCtx.setMessage(outbound)
            sendHook.sendMessageBefore(sendCtx)
            def result = new SendResult()
            result.setSendStatus(SendStatus.SEND_OK)
            sendCtx.setSendResult(result)
            sendHook.sendMessageAfter(sendCtx)
        }
        NeoCat.clearTrace()

        and: "2. 消费端钩子（模拟 300ms 延迟）"
        def inbound = new MessageExt()
        inbound.setTopic("orders")
        inbound.putUserProperty(TraceHeaders.ROOT_ID, outbound.getUserProperty(TraceHeaders.ROOT_ID))
        inbound.putUserProperty(TraceHeaders.PARENT_ID, outbound.getUserProperty(TraceHeaders.PARENT_ID))
        inbound.putUserProperty(TraceHeaders.SEND_TIME, Long.toString(System.currentTimeMillis() - 300L))

        def consumeCtx = new ConsumeMessageContext()
        consumeCtx.setConsumerGroup("billing-group")
        consumeCtx.setMsgList([inbound])
        consumeHook.consumeMessageBefore(consumeCtx)
        consumeCtx.setSuccess(true)
        consumeHook.consumeMessageAfter(consumeCtx)

        then:
        NeoCat.currentTraceId() == ""
        def list = trees()
        list.size() == 2

        def producerTree = list[0]
        producerTree.nodesList.every { it.kind != TestIngestDecoder.kind('REMOTE_CALL') }
        def producerNode = producerTree.getNodes(1)
        producerNode.kind == TestIngestDecoder.kind('TRANSACTION')
        producerNode.category == "RocketMQ.Producer"
        producerNode.name == "orders"
        producerNode.tagsMap["mq.topic"] == "orders"
        producerNode.tagsMap["mq.producerGroup"] == "order-producer-group"

        def consumerTree = list[1]
        consumerTree.rootMessageId == producerTree.rootMessageId
        consumerTree.parentMessageId == producerTree.messageId
        consumerTree.nodesCount == 2

        def consumerNode = consumerTree.getNodes(0)
        consumerNode.category == "RocketMQ.Consumer"
        consumerNode.name == "orders:billing-group"
        consumerNode.status == Transaction.SUCCESS

        def latencyNode = consumerTree.getNodes(1)
        latencyNode.category == "RocketMQ.Latency"
        latencyNode.name == "orders:billing-group"
        latencyNode.durationMs >= 250L
    }

    def "发送非 SEND_OK 与消费失败均标记 ERROR，且消费后清除线程上下文"() {
        given:
        def sendHook = new NeoCatRocketMqSendHook()
        def consumeHook = new NeoCatRocketMqConsumeHook()

        when: "发送返回 FLUSH_SLAVE_TIMEOUT"
        def sendCtx = new SendMessageContext()
        sendCtx.setMessage(new Message("orders", "x".bytes))
        sendHook.sendMessageBefore(sendCtx)
        def failResult = new SendResult()
        failResult.setSendStatus(SendStatus.FLUSH_SLAVE_TIMEOUT)
        sendCtx.setSendResult(failResult)
        sendHook.sendMessageAfter(sendCtx)

        and: "消费失败"
        def msg = new MessageExt()
        msg.setTopic("orders")
        msg.putUserProperty(TraceHeaders.ROOT_ID, "rmq-root-fail")
        def consumeCtx = new ConsumeMessageContext()
        consumeCtx.setConsumerGroup("retry-group")
        consumeCtx.setMsgList([msg])
        consumeHook.consumeMessageBefore(consumeCtx)
        consumeCtx.setSuccess(false)
        consumeHook.consumeMessageAfter(consumeCtx)

        then:
        NeoCat.currentTraceId() == ""
        def list = trees()
        list.size() == 2
        list[0].getNodes(0).status == Transaction.FAILURE
        list[0].getNodes(0).tagsMap["mq.sendStatus"] == "FLUSH_SLAVE_TIMEOUT"
        list[1].getNodes(0).name == "orders:retry-group"
        list[1].getNodes(0).status == Transaction.FAILURE
    }

    def "自动装配默认给 DefaultMQProducer 与 DefaultMQPushConsumer 注册钩子，关闭开关不注册"() {
        given:
        def runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatRocketMqConfiguration))
                .withBean(DefaultMQProducer, { new DefaultMQProducer("p-group") })
                .withBean(DefaultMQPushConsumer, { new DefaultMQPushConsumer("c-group") })

        expect:
        runner.run { context ->
            assert context.getBean(DefaultMQProducer).defaultMQProducerImpl.hasSendMessageHook()
            assert context.getBean(DefaultMQPushConsumer).defaultMQPushConsumerImpl.hasHook()
        }
        runner.withPropertyValues("neocat.instrumentation.rocketmq.enabled=false").run { context ->
            assert !context.getBean(DefaultMQProducer).defaultMQProducerImpl.hasSendMessageHook()
            assert !context.getBean(DefaultMQPushConsumer).defaultMQPushConsumerImpl.hasHook()
        }
    }
}
