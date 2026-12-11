package com.neocat.spring.kafka;

import com.neocat.spring.NeoCatSdkConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.RecordInterceptor;

/**
 * Kafka 自动插桩装配：按类路径存在 Spring Kafka 自动生效，
 * 可通过 {@code neocat.instrumentation.kafka.enabled=false} 关闭。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnClass({ ProducerFactory.class, RecordInterceptor.class })
@ConditionalOnProperty(prefix = "neocat.instrumentation.kafka", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class NeoCatKafkaConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public static NeoCatKafkaBeanPostProcessor neoCatKafkaBeanPostProcessor() {
        return new NeoCatKafkaBeanPostProcessor();
    }
}
