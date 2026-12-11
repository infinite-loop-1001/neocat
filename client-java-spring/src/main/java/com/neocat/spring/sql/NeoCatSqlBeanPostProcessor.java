package com.neocat.spring.sql;

import javax.sql.DataSource;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;

/**
 * 自动包装容器中的 {@link DataSource} Bean，提供框架无关的 CAT 风格 SQL 监控。
 */
public final class NeoCatSqlBeanPostProcessor implements BeanPostProcessor {

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        if (bean instanceof DataSource dataSource && !NeoCatDataSourceProxy.isWrapped(dataSource)) {
            return NeoCatDataSourceProxy.wrap(dataSource);
        }
        return bean;
    }
}
