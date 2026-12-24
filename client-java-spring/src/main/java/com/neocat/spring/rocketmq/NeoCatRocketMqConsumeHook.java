package com.neocat.spring.rocketmq;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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
 *   <li>每次消费开启独立的 {@code MessageTree}，根事务为 {@code TRANSACTION("RocketMQ.Consumer", "<topic>:<group>")}（不与生产端串联 Trace）；</li>
 *   <li>通过 {@code setDurationInMillis} 记录端到端消费延迟 {@code TRANSACTION("RocketMQ.Latency", "<topic>:<group>")}；</li>
 *   <li>{@code consumeMessageAfter} 在 {@code finally} 中必调 {@link NeoCat#clearTrace()}，杜绝线程复用污染。</li>
 * </ul>
 */
public final class NeoCatRocketMqConsumeHook implements ConsumeMessageHook {

    static final String CATEGORY_CONSUMER = "RocketMQ.Consumer";

    static final String CATEGORY_LATENCY = "RocketMQ.Latency";

    private static final String HOOK_NAME = "neocat-rocketmq-consume-hook";

    /**
     * 同一消费上下文只开一棵树。钩子被重复注册时，第二次 before 不能再 {@code clearTrace}，
     * 否则会把第一次已经开始的树丢掉。
     */
    private final Map<ConsumeMessageContext, Transaction> inFlight =
            Collections.synchronizedMap(new IdentityHashMap<>());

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
        if (messages.isEmpty() || inFlight.containsKey(context)) {
            return;
        }
        Transaction tx = null;
        try {
            MessageExt first = messages.get(0);
            String topic = Objects.isNull(first.getTopic()) || first.getTopic().isBlank()
                    ? "unknown" : first.getTopic().trim();
            String group = Objects.isNull(context.getConsumerGroup()) ? "" : context.getConsumerGroup().trim();
            String name = InstrumentationSupport.formatTopicGroup(topic, group);

            NeoCat.clearTrace();
            tx = NeoCat.newTransaction(CATEGORY_CONSUMER, name);
            inFlight.put(context, tx);
            tx.addTag("mq.topic", topic);
            if (!group.isBlank()) {
                tx.addTag("mq.group", group);
            }
            tx.addTag("mq.batchSize", Integer.toString(messages.size()));

            recordLatency(name, topic, group, first);
        } catch (Throwable ignored) {
            finishQuietly(context, tx);
        }
    }

    @Override
    public void consumeMessageAfter(ConsumeMessageContext context) {
        Transaction tx = Objects.isNull(context) ? null : inFlight.remove(context);
        try {
            if (Objects.nonNull(tx) && Objects.nonNull(context) && !context.isSuccess()) {
                tx.setStatus(Transaction.FAILURE);
            }
        } catch (Throwable ignored) {
            // 状态采集失败仍要结束事务并清理线程。
        } finally {
            finishQuietly(null, tx);
            NeoCat.clearTrace();
        }
    }

    private void finishQuietly(ConsumeMessageContext context, Transaction tx) {
        if (Objects.nonNull(context)) {
            inFlight.remove(context);
        }
        if (Objects.isNull(tx)) {
            return;
        }
        try {
            tx.complete();
        } catch (Throwable ignored) {
            // 监控完成异常不影响消费循环。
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
