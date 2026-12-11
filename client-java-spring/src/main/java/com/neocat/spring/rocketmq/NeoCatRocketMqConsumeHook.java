package com.neocat.spring.rocketmq;

import java.util.List;
import java.util.Objects;

import com.neocat.client.NeoCat;
import com.neocat.client.TraceHeaders;
import com.neocat.client.Transaction;
import com.neocat.spring.instrumentation.InstrumentationSupport;
import org.apache.rocketmq.client.hook.ConsumeMessageContext;
import org.apache.rocketmq.client.hook.ConsumeMessageHook;
import org.apache.rocketmq.common.message.MessageExt;

/**
 * RocketMQ 消费钩子：
 *
 * <ul>
 *   <li>先从首条消息 {@code UserProperty} 提取 Trace，再开根事务 {@code TRANSACTION("RocketMQ.Consumer", "<topic>:<group>")}；</li>
 *   <li>通过 {@code setDurationInMillis} 记录端到端消费延迟 {@code TRANSACTION("RocketMQ.Latency", "<topic>:<group>")}；</li>
 *   <li>{@code consumeMessageAfter} 在 {@code finally} 中必调 {@link NeoCat#clearTrace()}，杜绝线程复用污染。</li>
 * </ul>
 */
public final class NeoCatRocketMqConsumeHook implements ConsumeMessageHook {

    static final String CATEGORY_CONSUMER = "RocketMQ.Consumer";

    static final String CATEGORY_LATENCY = "RocketMQ.Latency";

    private static final String HOOK_NAME = "neocat-rocketmq-consume-hook";

    private static final ThreadLocal<Transaction> CURRENT = new ThreadLocal<>();

    @Override
    public String hookName() {
        return HOOK_NAME;
    }

    @Override
    public void consumeMessageBefore(ConsumeMessageContext context) {
        if (Objects.isNull(context)) {
            return;
        }
        List<MessageExt> messages = context.getMsgList();
        if (Objects.isNull(messages)) {
            return;
        }
        if (messages.isEmpty()) {
            return;
        }
        try {
            MessageExt first = messages.get(0);
            String topic = Objects.isNull(first.getTopic()) || first.getTopic().isBlank()
                    ? "unknown" : first.getTopic().trim();
            String group = Objects.isNull(context.getConsumerGroup()) ? "" : context.getConsumerGroup().trim();
            String name = InstrumentationSupport.formatTopicGroup(topic, group);

            NeoCat.extractTrace(first::getUserProperty);
            Transaction tx = NeoCat.newTransaction(CATEGORY_CONSUMER, name);
            tx.addTag("mq.topic", topic);
            if (!group.isBlank()) {
                tx.addTag("mq.group", group);
            }
            tx.addTag("mq.batchSize", Integer.toString(messages.size()));
            CURRENT.set(tx);

            recordLatency(name, topic, group, first);
        } catch (Throwable ignored) {
            // 监控钩子异常绝不影响消息消费。
        }
    }

    @Override
    public void consumeMessageAfter(ConsumeMessageContext context) {
        Transaction tx = CURRENT.get();
        try {
            if (Objects.nonNull(tx)) {
                if (Objects.nonNull(context) && !context.isSuccess()) {
                    tx.setStatus(Transaction.FAILURE);
                }
                tx.complete();
            }
        } catch (Throwable ignored) {
            // 监控完成异常不影响消费循环。
        } finally {
            CURRENT.remove();
            NeoCat.clearTrace();
        }
    }

    private static void recordLatency(String name, String topic, String group, MessageExt message) {
        long sendTime = InstrumentationSupport.parseSendTime(message.getUserProperty(TraceHeaders.SEND_TIME));
        if (sendTime <= 0L && message.getBornTimestamp() > 0L) {
            sendTime = message.getBornTimestamp();
        }
        if (sendTime <= 0L) {
            return;
        }
        long latencyMs = Math.max(0L, System.currentTimeMillis() - sendTime);
        try (Transaction latency = NeoCat.newTransaction(CATEGORY_LATENCY, name)) {
            latency.addTag("mq.topic", topic);
            if (!group.isBlank()) {
                latency.addTag("mq.group", group);
            }
            latency.setDurationInMillis(latencyMs);
        }
    }
}
