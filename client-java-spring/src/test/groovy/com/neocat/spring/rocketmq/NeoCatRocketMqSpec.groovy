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
import org.apache.rocketmq.client.impl.CommunicationMode
import org.apache.rocketmq.client.hook.SendMessageContext
import org.apache.rocketmq.client.producer.DefaultMQProducer
import org.apache.rocketmq.client.producer.SendResult
import org.apache.rocketmq.client.producer.SendStatus
import org.apache.rocketmq.common.message.Message
import org.apache.rocketmq.common.message.MessageExt
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import groovy.lang.GroovyClassLoader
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

    def "RocketMQ 收发钩子解耦不串联 Trace，仅传 SendTime 并按 topic:group 记 Consumer 与 Latency"() {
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
        inbound.putUserProperty(TraceHeaders.SEND_TIME, Long.toString(System.currentTimeMillis() - 300L))

        def consumeCtx = new ConsumeMessageContext()
        consumeCtx.setConsumerGroup("billing-group")
        consumeCtx.setMsgList([inbound])
        consumeHook.consumeMessageBefore(consumeCtx)
        consumeCtx.setSuccess(true)
        consumeHook.consumeMessageAfter(consumeCtx)

        then:
        NeoCat.currentTraceId() == ""
        outbound.getUserProperty(TraceHeaders.TRACEPARENT) == null
        def list = trees()
        list.size() == 2

        def producerTree = list[0]
        def producerNode = producerTree.getNodes(1)
        producerNode.kind == TestIngestDecoder.kind('TRANSACTION')
        producerNode.category == "RocketMQ.Producer"
        producerNode.name == "orders"
        producerNode.tagsMap["mq.topic"] == "orders"
        producerNode.tagsMap["mq.producerGroup"] == "order-producer-group"

        def consumerTree = list[1]
        consumerTree.traceId != producerTree.traceId
        consumerTree.callerNodeId == ""
        consumerTree.parentMessageId == ""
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
        msg.putUserProperty(TraceHeaders.TRACEPARENT, "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01")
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
            assert readImpl(context.getBean(DefaultMQProducer), DefaultMQProducer, "defaultMQProducerImpl").hasSendMessageHook()
            assert readImpl(context.getBean(DefaultMQPushConsumer), DefaultMQPushConsumer, "defaultMQPushConsumerImpl").hasHook()
        }
        runner.withPropertyValues("neocat.instrumentation.rocketmq.enabled=false").run { context ->
            assert !readImpl(context.getBean(DefaultMQProducer), DefaultMQProducer, "defaultMQProducerImpl").hasSendMessageHook()
            assert !readImpl(context.getBean(DefaultMQPushConsumer), DefaultMQPushConsumer, "defaultMQPushConsumerImpl").hasHook()
        }
    }

    def "同一发送上下文重复回调只产生一条 Producer 事务，下一次发送仍独立成树"() {
        given:
        def hook = new NeoCatRocketMqSendHook()
        def ok = new SendResult()
        ok.setSendStatus(SendStatus.SEND_OK)

        when:
        def first = new SendMessageContext()
        first.setMessage(new Message("orders", "x".bytes))
        hook.sendMessageBefore(first)
        hook.sendMessageBefore(first)
        first.setSendResult(ok)
        hook.sendMessageAfter(first)
        hook.sendMessageAfter(first)

        def second = new SendMessageContext()
        second.setMessage(new Message("payments", "y".bytes))
        hook.sendMessageBefore(second)
        second.setSendResult(ok)
        hook.sendMessageAfter(second)

        then:
        def list = trees()
        list.size() == 2
        list[0].nodesCount == 1
        list[0].getNodes(0).name == "orders"
        list[0].getNodes(0).status == Transaction.SUCCESS
        list[1].nodesCount == 1
        list[1].getNodes(0).name == "payments"
        list[1].getNodes(0).status == Transaction.SUCCESS
    }

    def "异步发送等到回调里的真实结果再结束，单向发送在第一次 after 结束"() {
        given:
        def hook = new NeoCatRocketMqSendHook()
        def async = new SendMessageContext()
        async.setCommunicationMode(CommunicationMode.ASYNC)
        async.setMessage(new Message("orders", "x".bytes))

        when: "调用线程上的空结果 after 还不提交"
        hook.sendMessageBefore(async)
        hook.sendMessageAfter(async)

        then:
        trees().empty

        when: "回调线程带回非 SEND_OK"
        def failed = new SendResult()
        failed.setSendStatus(SendStatus.FLUSH_DISK_TIMEOUT)
        async.setSendResult(failed)
        hook.sendMessageAfter(async)
        def oneway = new SendMessageContext()
        oneway.setCommunicationMode(CommunicationMode.ONEWAY)
        oneway.setMessage(new Message("audit", "y".bytes))
        hook.sendMessageBefore(oneway)
        hook.sendMessageAfter(oneway)

        then:
        def list = trees()
        list.size() == 2
        list[0].getNodes(0).name == "orders"
        list[0].getNodes(0).status == Transaction.FAILURE
        list[0].getNodes(0).tagsMap["mq.sendStatus"] == "FLUSH_DISK_TIMEOUT"
        list[1].getNodes(0).name == "audit"
        list[1].getNodes(0).status == Transaction.SUCCESS
    }

    def "同线程连续发起两条异步发送后在另一线程回调，各自独立成树且不误标 INCOMPLETE"() {
        given:
        def hook = new NeoCatRocketMqSendHook()
        def first = new SendMessageContext()
        first.setCommunicationMode(CommunicationMode.ASYNC)
        first.setMessage(new Message("orders", "1".bytes))
        def second = new SendMessageContext()
        second.setCommunicationMode(CommunicationMode.ASYNC)
        second.setMessage(new Message("payments", "2".bytes))
        def ok = new SendResult()
        ok.setSendStatus(SendStatus.SEND_OK)
        def failed = new SendResult()
        failed.setSendStatus(SendStatus.FLUSH_SLAVE_TIMEOUT)

        when: "同一 AsyncSender 线程连续发送两条消息，空结果 after 均先返回"
        hook.sendMessageBefore(first)
        hook.sendMessageAfter(first)
        String traceAfterFirst = NeoCat.currentTraceId()
        hook.sendMessageBefore(second)
        hook.sendMessageAfter(second)
        String traceAfterSecond = NeoCat.currentTraceId()

        and: "模拟 Netty 回调线程在另一线程先完成 first，再完成 second"
        def callback = Thread.start {
            first.setSendResult(ok)
            hook.sendMessageAfter(first)
            second.setSendResult(failed)
            hook.sendMessageAfter(second)
        }
        callback.join(2000)

        then: "发送线程已解绑，两条消息各自独立成树且保留真实结果"
        traceAfterFirst == ""
        traceAfterSecond == ""
        def list = trees()
        list.size() == 2
        list.every { it.nodesCount == 1 }
        def firstNode = list.find { it.getNodes(0).name == "orders" }.getNodes(0)
        def secondNode = list.find { it.getNodes(0).name == "payments" }.getNodes(0)
        firstNode.status == Transaction.SUCCESS
        secondNode.status == Transaction.FAILURE
        secondNode.tagsMap["mq.sendStatus"] == "FLUSH_SLAVE_TIMEOUT"
    }

    def "同一消费上下文重复回调只产生一棵树且不增加丢弃计数"() {
        given:
        long droppedBefore = NeoCat.dropped()
        def hook = new NeoCatRocketMqConsumeHook()
        def msg = new MessageExt()
        msg.setTopic("orders")
        def ctx = new ConsumeMessageContext()
        ctx.setConsumerGroup("billing-group")
        ctx.setMsgList([msg])

        when:
        hook.consumeMessageBefore(ctx)
        hook.consumeMessageBefore(ctx)
        ctx.setSuccess(true)
        hook.consumeMessageAfter(ctx)
        hook.consumeMessageAfter(ctx)

        then:
        NeoCat.dropped() == droppedBefore
        NeoCat.currentTraceId() == ""
        def list = trees()
        list.size() == 1
        list[0].getNodes(0).name == "orders:billing-group"
        list[0].getNodes(0).status == Transaction.SUCCESS
    }

    def "生产者与 RocketMQTemplate 共用实例时发送钩子只注册一次"() {
        given:
        def producer = new DefaultMQProducer("p-group")
        def bpp = new NeoCatRocketMqBeanPostProcessor()
        def templateClass = new GroovyClassLoader().parseClass('''
package org.apache.rocketmq.spring.core
class RocketMQTemplate {
    Object producer
    Object getProducer() { return producer }
}
''')
        def template = templateClass.getDeclaredConstructor().newInstance()
        template.producer = producer

        when:
        bpp.postProcessAfterInitialization(producer, "producer")
        bpp.postProcessAfterInitialization(template, "rocketMQTemplate")
        bpp.postProcessAfterInitialization(producer, "producer-again")

        then:
        def hooks = readHooks(readImpl(producer, DefaultMQProducer, "defaultMQProducerImpl"), "sendMessageHookList")
        hooks.size() == 1
        hooks[0] instanceof NeoCatRocketMqSendHook
    }

    private static Object readImpl(Object target, Class<?> owner, String fieldName) {
        def field = owner.getDeclaredField(fieldName)
        field.accessible = true
        return field.get(target)
    }

    private static List readHooks(Object impl, String fieldName) {
        def field = impl.class.getDeclaredField(fieldName)
        field.accessible = true
        return field.get(impl) as List
    }
}
