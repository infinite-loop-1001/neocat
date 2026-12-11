package com.neocat.spring;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * 自动装配：周期性调用 {@code NeoCat.logJvmHeartbeat()} 上报实例 JVM 指标。
 *
 * <p>默认开启（60s 一次），可通过 {@code neocat.heartbeat.enabled=false} 关闭。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnProperty(prefix = "neocat.heartbeat", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(NeoCatHeartbeatProperties.class)
public class NeoCatHeartbeatConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public NeoCatHeartbeatScheduler neoCatHeartbeatScheduler(NeoCatHeartbeatProperties properties) {
        return new NeoCatHeartbeatScheduler(properties);
    }
}
