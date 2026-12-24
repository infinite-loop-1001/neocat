package com.neocat.spring.kafka;

import java.lang.reflect.Field;
import java.util.Objects;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.kafka.config.AbstractKafkaListenerContainerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.core.ProducerPostProcessor;
import org.springframework.kafka.listener.CompositeRecordInterceptor;
import org.springframework.kafka.listener.RecordInterceptor;

/**
 * 自动给 Spring Kafka 的 {@link ProducerFactory} 注册代理后处理器，
 * 并给 {@link AbstractKafkaListenerContainerFactory} 安装 {@link NeoCatKafkaRecordInterceptor}。
 */
public final class NeoCatKafkaBeanPostProcessor implements BeanPostProcessor {

    private static final ProducerPostProcessor<Object, Object> PRODUCER_WRAPPER = NeoCatKafkaProducerProxy::wrap;

    @Override
    @SuppressWarnings({ "unchecked", "rawtypes" })
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof ProducerFactory factory) {
            if (!factory.getPostProcessors().contains(PRODUCER_WRAPPER)) {
                factory.addPostProcessor(PRODUCER_WRAPPER);
            }
        }
        if (bean instanceof AbstractKafkaListenerContainerFactory<?, ?, ?> containerFactory) {
            installRecordInterceptor(containerFactory);
        }
        return bean;
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static void installRecordInterceptor(AbstractKafkaListenerContainerFactory<?, ?, ?> containerFactory) {
        String groupId = Objects.nonNull(containerFactory.getContainerProperties())
                ? containerFactory.getContainerProperties().getGroupId() : "";
        RecordInterceptor ours = new NeoCatKafkaRecordInterceptor(groupId);
        RecordInterceptor existing = currentRecordInterceptor(containerFactory);
        if (existing instanceof NeoCatKafkaRecordInterceptor
                || (existing instanceof CompositeRecordInterceptor composite && containsNeoCat(composite))) {
            return;
        }
        if (Objects.isNull(existing)) {
            containerFactory.setRecordInterceptor(ours);
            return;
        }
        containerFactory.setRecordInterceptor(new CompositeRecordInterceptor(existing, ours));
    }

    /**
     * Spring Kafka 3.2 的 {@code getRecordInterceptor()} 不是公开方法，直接 set 会清掉业务拦截器。
     */
    @SuppressWarnings("unchecked")
    private static RecordInterceptor<Object, Object> currentRecordInterceptor(
            AbstractKafkaListenerContainerFactory<?, ?, ?> containerFactory) {
        try {
            Field field = AbstractKafkaListenerContainerFactory.class.getDeclaredField("recordInterceptor");
            field.setAccessible(true);
            return (RecordInterceptor<Object, Object>) field.get(containerFactory);
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    @SuppressWarnings("rawtypes")
    private static boolean containsNeoCat(CompositeRecordInterceptor composite) {
        try {
            Field field = CompositeRecordInterceptor.class.getDeclaredField("delegates");
            field.setAccessible(true);
            Object value = field.get(composite);
            if (value instanceof Iterable<?> delegates) {
                for (Object delegate : delegates) {
                    if (delegate instanceof NeoCatKafkaRecordInterceptor
                            || (delegate instanceof CompositeRecordInterceptor nested && containsNeoCat(nested))) {
                        return true;
                    }
                }
            }
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
        return false;
    }
}
