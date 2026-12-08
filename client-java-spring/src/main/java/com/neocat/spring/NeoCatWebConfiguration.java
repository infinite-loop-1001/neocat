package com.neocat.spring;

import java.util.List;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 自动装配：把 {@link NeoCatWebInterceptor} 注册到 Spring MVC（技术设计 04 §8.3）。
 *
 * <p>SDK 入口是静态 {@code NeoCat}，本配置只负责拦截器、路径映射与白名单。
 * SDK 未配置 endpoint 时由静态入口降级为 no-op，不影响业务启动。
 * 所有 Bean 都是 {@code @ConditionalOnMissingBean}：要用自己的拦截器或路径规则时，
 * 直接定义同类型 Bean 即可覆盖。
 */
@AutoConfiguration(after = NeoCatSdkConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "neocat.web", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(NeoCatWebProperties.class)
public class NeoCatWebConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NeoCatWebInterceptor neoCatWebInterceptor(NeoCatWebProperties properties) {
        return new NeoCatWebInterceptor(properties);
    }

    @Bean
    @ConditionalOnMissingBean(name = "neocatWebMvcConfigurer")
    public WebMvcConfigurer neocatWebMvcConfigurer(NeoCatWebInterceptor interceptor,
                                                   NeoCatWebProperties properties) {
        return new WebMvcConfigurer() {

            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                List<String> include = properties.getIncludePatterns();
                var registration = registry.addInterceptor(interceptor)
                        .excludePathPatterns(properties.getExcludePatterns())
                        .order(properties.getOrder());
                // 空集合 = 不过滤路径：交给 MVC 默认「匹配全部」，与 include=/** 等价。
                if (!include.isEmpty()) {
                    registration.addPathPatterns(include);
                }
            }
        };
    }
}
