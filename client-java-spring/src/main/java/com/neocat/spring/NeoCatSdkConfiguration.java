package com.neocat.spring;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/**
 * NeoCat 静态 SDK 的 Spring 生命周期装配。
 *
 * <p>配置读取由 {@code client-java} 自己完成：系统属性优先于环境变量。这里不创建
 * {@code NeoCat} Bean，只注册 JVM 关闭钩子；HTTP 拦截器由 {@link NeoCatWebConfiguration}
 * 注册并直接调用静态 API。
 */
@AutoConfiguration
public class NeoCatSdkConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public NeoCatShutdownHook neoCatShutdownHook() {
        return new NeoCatShutdownHook();
    }
}
