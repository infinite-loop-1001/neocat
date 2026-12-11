package com.neocat.spring.kafka;

import java.util.Objects;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.kafka.config.AbstractKafkaListenerContainerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.core.ProducerPostProcessor;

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
                factory.addPostProcessor((ProducerPostProcessor) PRODUCER_WRAPPER);
            }
        }
        if (bean instanceof AbstractKafkaListenerContainerFactory<?, ?, ?> containerFactory) {
            String groupId = Objects.nonNull(containerFactory.getContainerProperties())
                    ? containerFactory.getContainerProperties().getGroupId() : "";
            containerFactory.setRecordInterceptor(new NeoCatKafkaRecordInterceptor(groupId));
        }
        return bean;
    }
}
