package com.neocat.spring.feign;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;

import feign.Client;

/**
 * 自动包装容器中的 {@link Client} Bean，启用 OpenFeign 远程调用打点与 Trace 透传。
 */
public final class NeoCatFeignBeanPostProcessor implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof Client client && !(bean instanceof NeoCatFeignClient)) {
            return new NeoCatFeignClient(client);
        }
        return bean;
    }
}
