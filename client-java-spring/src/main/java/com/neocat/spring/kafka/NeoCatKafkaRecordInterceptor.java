package com.neocat.spring.kafka;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

import com.neocat.client.NeoCat;
import com.neocat.client.TraceHeaders;
import com.neocat.client.Transaction;
import com.neocat.spring.instrumentation.InstrumentationSupport;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerGroupMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.Headers;
import org.springframework.kafka.listener.RecordInterceptor;
import org.springframework.lang.Nullable;

/**
 * Spring Kafka 消费拦截器：
 *
 * <ul>
 *   <li>先从消息 {@link Headers} 提取上游 Trace，再开根事务 {@code TRANSACTION("Kafka.Consumer", "<topic>:<group>")}；</li>
 *   <li>通过 {@code setDurationInMillis} 记录端到端消费延迟 {@code TRANSACTION("Kafka.Latency", "<topic>:<group>")}；</li>
 *   <li>{@code afterRecord} 在 {@code finally} 中必调 {@link NeoCat#clearTrace()}，杜绝消费线程复用污染。</li>
 * </ul>
 */
public final class NeoCatKafkaRecordInterceptor<K, V> implements RecordInterceptor<K, V> {

    static final String CATEGORY_CONSUMER = "Kafka.Consumer";

    static final String CATEGORY_LATENCY = "Kafka.Latency";

    private static final ThreadLocal<Transaction> CURRENT = new ThreadLocal<>();

    private final String fallbackGroup;

    public NeoCatKafkaRecordInterceptor() {
        this("");
    }

    public NeoCatKafkaRecordInterceptor(String fallbackGroup) {
        this.fallbackGroup = Objects.requireNonNullElse(fallbackGroup, "").trim();
    }

    @Override
    public ConsumerRecord<K, V> intercept(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        if (Objects.isNull(record)) {
            return null;
        }
        try {
            String topic = Objects.isNull(record.topic()) || record.topic().isBlank()
                    ? "unknown" : record.topic().trim();
            String group = resolveGroup(consumer);
            String name = InstrumentationSupport.formatTopicGroup(topic, group);

            Headers headers = record.headers();
            if (Objects.nonNull(headers)) {
                NeoCat.extractTrace(key -> readHeader(headers, key));
            }
            Transaction tx = NeoCat.newTransaction(CATEGORY_CONSUMER, name);
            tx.addTag("mq.topic", topic);
            if (!group.isBlank()) {
                tx.addTag("mq.group", group);
            }
            tx.addTag("mq.partition", Integer.toString(record.partition()));
            CURRENT.set(tx);

            recordLatency(name, topic, group, record);
        } catch (Throwable ignored) {
            // 监控插桩异常绝不影响消息消费。
        }
        return record;
    }

    @Override
    public void failure(ConsumerRecord<K, V> record, Exception exception, Consumer<K, V> consumer) {
        Transaction tx = CURRENT.get();
        if (Objects.nonNull(tx)) {
            if (Objects.nonNull(exception)) {
                tx.setStatus(exception);
            } else {
                tx.setStatus(Transaction.FAILURE);
            }
        }
    }

    @Override
    public void afterRecord(ConsumerRecord<K, V> record, Consumer<K, V> consumer) {
        Transaction tx = CURRENT.get();
        try {
            if (Objects.nonNull(tx)) {
                tx.complete();
            }
        } catch (Throwable ignored) {
            // 监控完成异常不影响消费循环。
        } finally {
            CURRENT.remove();
            NeoCat.clearTrace();
        }
    }

    private void recordLatency(String name, String topic, String group, ConsumerRecord<K, V> record) {
        long sendTime = -1L;
        if (Objects.nonNull(record.headers())) {
            sendTime = InstrumentationSupport.parseSendTime(readHeader(record.headers(), TraceHeaders.SEND_TIME));
        }
        if (sendTime <= 0L && record.timestamp() > 0L) {
            sendTime = record.timestamp();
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

    private String resolveGroup(@Nullable Consumer<K, V> consumer) {
        if (Objects.nonNull(consumer)) {
            try {
                ConsumerGroupMetadata metadata = consumer.groupMetadata();
                if (Objects.nonNull(metadata) && Objects.nonNull(metadata.groupId())
                        && !metadata.groupId().isBlank()) {
                    return metadata.groupId().trim();
                }
            } catch (Throwable ignored) {
                // 部分测试或无组消费模式不支持 groupMetadata，回退容器配置的 groupId。
            }
        }
        return fallbackGroup;
    }

    @Nullable
    private static String readHeader(Headers headers, String key) {
        Header header = headers.lastHeader(key);
        if (Objects.isNull(header) || Objects.isNull(header.value())) {
            return null;
        }
        return new String(header.value(), StandardCharsets.UTF_8);
    }
}
