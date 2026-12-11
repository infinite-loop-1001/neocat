package com.neocat.spring.kafka;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

import com.neocat.client.NeoCat;
import com.neocat.client.TraceHeaders;
import com.neocat.client.Transaction;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Headers;

/**
 * Kafka {@link Producer} 代理工厂：记录 {@code TRANSACTION("Kafka.Producer", "<topic>")}
 * 并向消息 {@link Headers} 注入 {@code X-NC-Root-Id}、{@code X-NC-Parent-Id} 与 {@code X-NC-Send-Time}。
 *
 * <p>按设计决策不额外发送 {@code REMOTE_CALL}。
 */
public final class NeoCatKafkaProducerProxy {

    static final String CATEGORY_PRODUCER = "Kafka.Producer";

    private NeoCatKafkaProducerProxy() {
    }

    @SuppressWarnings("unchecked")
    public static <K, V> Producer<K, V> wrap(Producer<K, V> target) {
        Objects.requireNonNull(target, "target");
        if (isWrapped(target)) {
            return target;
        }
        return (Producer<K, V>) Proxy.newProxyInstance(
                target.getClass().getClassLoader(),
                new Class<?>[] { Producer.class },
                new ProducerHandler(target));
    }

    public static boolean isWrapped(Object candidate) {
        return Objects.nonNull(candidate)
                && Proxy.isProxyClass(candidate.getClass())
                && Proxy.getInvocationHandler(candidate) instanceof ProducerHandler;
    }

    private static void setHeader(Headers headers, String key, String value) {
        headers.remove(key);
        headers.add(key, value.getBytes(StandardCharsets.UTF_8));
    }

    private static Object invokeTarget(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }

    private static final class ProducerHandler implements InvocationHandler {

        private final Producer<?, ?> target;

        private ProducerHandler(Producer<?, ?> target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (Objects.equals(method.getDeclaringClass(), Object.class)) {
                return invokeTarget(target, method, args);
            }
            if (!Objects.equals("send", method.getName()) || Objects.isNull(args)
                    || args.length == 0 || !(args[0] instanceof ProducerRecord<?, ?> record)) {
                return invokeTarget(target, method, args);
            }
            String topic = Objects.isNull(record.topic()) || record.topic().isBlank()
                    ? "unknown" : record.topic().trim();
            Transaction tx = NeoCat.newTransaction(CATEGORY_PRODUCER, topic);
            tx.addTag("mq.topic", topic);
            injectHeaders(record);
            try {
                return invokeTarget(target, method, args);
            } catch (Throwable ex) {
                tx.setStatus(ex);
                throw ex;
            } finally {
                tx.complete();
            }
        }

        private static void injectHeaders(ProducerRecord<?, ?> record) {
            try {
                Headers headers = record.headers();
                if (Objects.isNull(headers)) {
                    return;
                }
                NeoCat.injectTrace((key, value) -> setHeader(headers, key, value));
                setHeader(headers, TraceHeaders.SEND_TIME, Long.toString(System.currentTimeMillis()));
            } catch (Throwable ignored) {
                // Header 注入失败不影响消息发送。
            }
        }
    }
}
