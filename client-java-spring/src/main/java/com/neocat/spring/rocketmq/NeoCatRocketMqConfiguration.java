package com.neocat.spring.rocketmq;

import com.neocat.spring.NeoCatSdkConfiguration;
import org.apache.rocketmq.client.hook.ConsumeMessageHook;
import org.apache.rocketmq.client.hook.SendMessageHook;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * RocketMQ 自动插桩装配：按类路径存在 RocketMQ Client 自动生效，
 * 可通过 {@code neocat.instrumentation.rocketmq.enabled=false} 关闭。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnClass({ SendMessageHook.class, ConsumeMessageHook.class })
@ConditionalOnProperty(prefix = "neocat.instrumentation.rocketmq", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class NeoCatRocketMqConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public static NeoCatRocketMqBeanPostProcessor neoCatRocketMqBeanPostProcessor() {
        return new NeoCatRocketMqBeanPostProcessor();
    }
}
