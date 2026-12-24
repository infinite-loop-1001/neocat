package com.neocat.spring.rocketmq;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

import com.neocat.client.NeoCat;
import com.neocat.client.TraceHeaders;
import com.neocat.client.Transaction;
import org.apache.rocketmq.client.hook.SendMessageContext;
import org.apache.rocketmq.client.hook.SendMessageHook;
import org.apache.rocketmq.client.impl.CommunicationMode;
import org.apache.rocketmq.client.producer.SendResult;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.message.Message;

/**
 * RocketMQ 发送钩子：记录 {@code TRANSACTION("RocketMQ.Producer", "<topic>")}
 * 并通过 {@code Message.putUserProperty} 写入 {@code X-NC-Send-Time} 用于消费端计算单跳延迟。
 *
 * <p>MQ 生产与消费异步解耦，不进行跨服务 Trace 串联。
 */
public final class NeoCatRocketMqSendHook implements SendMessageHook {

    static final String CATEGORY_PRODUCER = "RocketMQ.Producer";

    private static final String HOOK_NAME = "neocat-rocketmq-send-hook";

    /**
     * 按本次发送上下文持有事务。异步发送会先在调用线程以空结果回调 after，
     * 真正的发送结果在另一条线程再次回调；同一上下文重复回调只保留第一次 before。
     */
    private final Map<SendMessageContext, Transaction> inFlight =
            Collections.synchronizedMap(new IdentityHashMap<>());

    @Override
    public String hookName() {
        return HOOK_NAME;
    }

    @Override
    public void sendMessageBefore(SendMessageContext context) {
        if (Objects.isNull(context) || Objects.isNull(context.getMessage()) || inFlight.containsKey(context)) {
            return;
        }
        Transaction tx = null;
        try {
            Message message = context.getMessage();
            String topic = Objects.isNull(message.getTopic()) || message.getTopic().isBlank()
                    ? "unknown" : message.getTopic().trim();
            boolean isRootTree = NeoCat.currentMessageId().isEmpty();
            tx = NeoCat.newTransaction(CATEGORY_PRODUCER, topic);
            inFlight.put(context, tx);
            tx.addTag("mq.topic", topic);
            if (Objects.nonNull(context.getProducerGroup()) && !context.getProducerGroup().isBlank()) {
                tx.addTag("mq.producerGroup", context.getProducerGroup().trim());
            }
            message.putUserProperty(TraceHeaders.SEND_TIME, Long.toString(System.currentTimeMillis()));
            if (Objects.equals(context.getCommunicationMode(), CommunicationMode.ASYNC) && isRootTree) {
                // ASYNC 在另一条线程回调结束；只解绑独立根树，避免同线程池下一条消息挂进本树并互相弹出。
                NeoCat.detachTrace();
            }
        } catch (Throwable ignored) {
            finishQuietly(context, tx);
        }
    }

    @Override
    public void sendMessageAfter(SendMessageContext context) {
        if (Objects.isNull(context) || waitingForAsyncResult(context)) {
            return;
        }
        Transaction tx = inFlight.remove(context);
        if (Objects.isNull(tx)) {
            return;
        }
        try {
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
        } catch (Throwable ignored) {
            // 状态采集失败仍要结束事务，避免发送线程留下未完成树。
        } finally {
            finishQuietly(null, tx);
        }
    }

    private static boolean waitingForAsyncResult(SendMessageContext context) {
        return Objects.equals(context.getCommunicationMode(), CommunicationMode.ASYNC)
                && Objects.isNull(context.getException())
                && Objects.isNull(context.getSendResult());
    }

    private void finishQuietly(SendMessageContext context, Transaction tx) {
        if (Objects.nonNull(context)) {
            inFlight.remove(context);
        }
        if (Objects.isNull(tx)) {
            return;
        }
        try {
            tx.complete();
        } catch (Throwable ignored) {
            // 监控完成异常不影响消息发送。
        }
    }
}
