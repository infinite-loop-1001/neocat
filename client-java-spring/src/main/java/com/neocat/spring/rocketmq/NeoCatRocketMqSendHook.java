package com.neocat.spring.rocketmq;

import java.util.Objects;

import com.neocat.client.NeoCat;
import com.neocat.client.TraceHeaders;
import com.neocat.client.Transaction;
import org.apache.rocketmq.client.hook.SendMessageContext;
import org.apache.rocketmq.client.hook.SendMessageHook;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;

/**
 * RocketMQ 发送钩子：记录 {@code TRANSACTION("RocketMQ.Producer", "<topic>")}
 * 并通过 {@code Message.putUserProperty} 透传 Trace 与 {@code X-NC-Send-Time}。
 *
 * <p>按设计决策不额外发送 {@code REMOTE_CALL}。
 */
public final class NeoCatRocketMqSendHook implements SendMessageHook {

    static final String CATEGORY_PRODUCER = "RocketMQ.Producer";

    private static final String HOOK_NAME = "neocat-rocketmq-send-hook";

    private static final ThreadLocal<Transaction> CURRENT = new ThreadLocal<>();

    @Override
    public String hookName() {
        return HOOK_NAME;
    }

    @Override
    public void sendMessageBefore(SendMessageContext context) {
        if (Objects.isNull(context) || Objects.isNull(context.getMessage())) {
            return;
        }
        try {
            Message message = context.getMessage();
            String topic = Objects.isNull(message.getTopic()) || message.getTopic().isBlank()
                    ? "unknown" : message.getTopic().trim();
            Transaction tx = NeoCat.newTransaction(CATEGORY_PRODUCER, topic);
            tx.addTag("mq.topic", topic);
            if (Objects.nonNull(context.getProducerGroup()) && !context.getProducerGroup().isBlank()) {
                tx.addTag("mq.producerGroup", context.getProducerGroup().trim());
            }
            NeoCat.injectTrace(message::putUserProperty);
            message.putUserProperty(TraceHeaders.SEND_TIME, Long.toString(System.currentTimeMillis()));
            CURRENT.set(tx);
        } catch (Throwable ignored) {
            // 监控钩子异常绝不影响消息发送。
        }
    }

    @Override
    public void sendMessageAfter(SendMessageContext context) {
        Transaction tx = CURRENT.get();
        if (Objects.isNull(tx)) {
            return;
        }
        try {
            if (Objects.nonNull(context)) {
                if (Objects.nonNull(context.getException())) {
                    tx.setStatus(context.getException());
                } else {
                    SendResult result = context.getSendResult();
                    if (Objects.nonNull(result)
                            && !Objects.equals(result.getSendStatus(), SendStatus.SEND_OK)) {
                        tx.setStatus(Transaction.FAILURE);
                        if (Objects.nonNull(result.getSendStatus())) {
                            tx.addTag("mq.sendStatus", result.getSendStatus().name());
                        }
                    }
                }
            }
            tx.complete();
        } catch (Throwable ignored) {
            // 监控完成异常不影响消息发送。
        } finally {
            CURRENT.remove();
        }
    }
}
