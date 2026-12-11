package com.neocat.spring.redis;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * 自动包装容器中的 {@link RedisConnectionFactory} Bean，采集 {@code CACHE / Redis.<CMD>} 事务。
 */
public final class NeoCatRedisBeanPostProcessor implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof RedisConnectionFactory factory && !NeoCatRedisProxy.isWrapped(factory)) {
            return NeoCatRedisProxy.wrap(factory);
        }
        return bean;
    }
}
