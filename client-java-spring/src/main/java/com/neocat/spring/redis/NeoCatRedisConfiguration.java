package com.neocat.spring.redis;

import com.neocat.spring.NeoCatSdkConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.RedisConnectionFactory;

/**
 * Redis 自动插桩装配：按类路径存在 {@link RedisConnectionFactory} 自动生效，
 * 可通过 {@code neocat.instrumentation.redis.enabled=false} 关闭。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnClass(RedisConnectionFactory.class)
@ConditionalOnProperty(prefix = "neocat.instrumentation.redis", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class NeoCatRedisConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public static NeoCatRedisBeanPostProcessor neoCatRedisBeanPostProcessor() {
        return new NeoCatRedisBeanPostProcessor();
    }
}
