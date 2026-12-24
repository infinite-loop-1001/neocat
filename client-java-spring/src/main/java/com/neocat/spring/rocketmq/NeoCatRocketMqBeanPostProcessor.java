package com.neocat.spring.rocketmq;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Objects;

import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.impl.consumer.DefaultMQPushConsumerImpl;
import org.apache.rocketmq.client.impl.producer.DefaultMQProducerImpl;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * 自动为容器中的 {@link DefaultMQProducer} / {@link DefaultMQPushConsumer} 注册 NeoCat 收发钩子，
 * 同时通过轻量反射兼容 {@code RocketMQTemplate.getProducer()} 而不强依赖 starter。
 */
public final class NeoCatRocketMqBeanPostProcessor implements BeanPostProcessor {

    private final NeoCatRocketMqSendHook sendHook;

    private final NeoCatRocketMqConsumeHook consumeHook;

    public NeoCatRocketMqBeanPostProcessor() {
        this.sendHook = new NeoCatRocketMqSendHook();
        this.consumeHook = new NeoCatRocketMqConsumeHook();
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof DefaultMQProducer producer) {
            registerProducerHook(producer);
        } else if (bean instanceof DefaultMQPushConsumer consumer) {
            registerConsumerHook(consumer);
        } else if (Objects.equals("org.apache.rocketmq.spring.core.RocketMQTemplate", bean.getClass().getName())) {
            registerTemplateProducerHook(bean);
        }
        return bean;
    }

    /**
     * RocketMQ 4.9.1 的 {@code getDefaultMQProducerImpl()} 已过时且无替代注册入口，
     * 直接读取非过时的受保护字段 {@code defaultMQProducerImpl} 以避开废弃 API。
     */
    private void registerProducerHook(DefaultMQProducer producer) {
        try {
            DefaultMQProducerImpl impl = resolveImpl(
                    producer, DefaultMQProducer.class, "defaultMQProducerImpl", DefaultMQProducerImpl.class);
            if (Objects.nonNull(impl) && !containsHook(impl, "sendMessageHookList", sendHook)) {
                impl.registerSendMessageHook(sendHook);
            }
        } catch (Throwable ignored) {
            // 钩子注册失败不影响业务启动。
        }
    }

    /**
     * RocketMQ 4.9.1 的 {@code getDefaultMQPushConsumerImpl()} 已过时且无替代注册入口，
     * 直接读取非过时的受保护字段 {@code defaultMQPushConsumerImpl} 以避开废弃 API。
     */
    private void registerConsumerHook(DefaultMQPushConsumer consumer) {
        try {
            DefaultMQPushConsumerImpl impl = resolveImpl(
                    consumer, DefaultMQPushConsumer.class, "defaultMQPushConsumerImpl", DefaultMQPushConsumerImpl.class);
            if (Objects.nonNull(impl) && !containsHook(impl, "consumeMessageHookList", consumeHook)) {
                impl.registerConsumeMessageHook(consumeHook);
            }
        } catch (Throwable ignored) {
            // 钩子注册失败不影响业务启动。
        }
    }

    private static <T> T resolveImpl(Object target, Class<?> owner, String fieldName, Class<T> implType) {
        try {
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            Object value = field.get(target);
            return implType.isInstance(value) ? implType.cast(value) : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    /**
     * RocketMQ Spring Starter 同时暴露 {@code DefaultMQProducer} 与 {@code RocketMQTemplate}，
     * 二者指向同一个生产者。钩子列表只追加、不判重，重复注册会让一次发送回调两次。
     */
    private static boolean containsHook(Object impl, String fieldName, Object hook) {
        try {
            Field field = impl.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            Object value = field.get(impl);
            return value instanceof List<?> hooks && hooks.contains(hook);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private void registerTemplateProducerHook(Object template) {
        try {
            Method getter = template.getClass().getMethod("getProducer");
            Object producer = getter.invoke(template);
            if (producer instanceof DefaultMQProducer mqProducer) {
                registerProducerHook(mqProducer);
            }
        } catch (Throwable ignored) {
            // 反射兼容失败静默降级。
        }
    }
}
