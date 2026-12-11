package com.neocat.spring.feign;

import com.neocat.spring.NeoCatSdkConfiguration;
import feign.Client;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * OpenFeign 自动插桩装配：按类路径自动生效，可通过
 * {@code neocat.instrumentation.feign.enabled=false} 关闭。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnClass(Client.class)
@ConditionalOnProperty(prefix = "neocat.instrumentation.feign", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class NeoCatFeignConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public static NeoCatFeignBeanPostProcessor neoCatFeignBeanPostProcessor() {
        return new NeoCatFeignBeanPostProcessor();
    }
}
