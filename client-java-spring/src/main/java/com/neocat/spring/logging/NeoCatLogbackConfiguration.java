package com.neocat.spring.logging;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.AppenderBase;
import com.neocat.spring.NeoCatSdkConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Logback 错误日志自动采集装配：可通过 {@code neocat.instrumentation.logging.enabled=false} 关闭。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnClass({ LoggerContext.class, AppenderBase.class })
@ConditionalOnProperty(prefix = "neocat.instrumentation.logging", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(NeoCatLoggingProperties.class)
public class NeoCatLogbackConfiguration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public NeoCatLogbackInstaller neoCatLogbackInstaller(NeoCatLoggingProperties properties) {
        return new NeoCatLogbackInstaller(properties);
    }
}
