package com.neocat.spring.logging;

import com.neocat.spring.NeoCatSdkConfiguration;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Log4j2 错误日志自动采集装配：可通过 {@code neocat.instrumentation.logging.enabled=false} 关闭。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnClass({ LoggerContext.class, AbstractAppender.class })
@ConditionalOnProperty(prefix = "neocat.instrumentation.logging", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(NeoCatLoggingProperties.class)
public class NeoCatLog4j2Configuration {

    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean
    public NeoCatLog4j2Installer neoCatLog4j2Installer(NeoCatLoggingProperties properties) {
        return new NeoCatLog4j2Installer(properties);
    }
}
