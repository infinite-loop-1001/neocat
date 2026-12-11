package com.neocat.spring.sql;

import javax.sql.DataSource;

import com.neocat.spring.NeoCatSdkConfiguration;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * MySQL / SQL 自动插桩装配：基于 JDBC 层代理通吃 MyBatis/JPA/JdbcTemplate，
 * 可通过 {@code neocat.instrumentation.sql.enabled=false} 关闭。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnClass(DataSource.class)
@ConditionalOnProperty(prefix = "neocat.instrumentation.sql", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class NeoCatSqlConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public static NeoCatSqlBeanPostProcessor neoCatSqlBeanPostProcessor() {
        return new NeoCatSqlBeanPostProcessor();
    }
}
