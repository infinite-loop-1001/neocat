package com.neocat.identity.api.http.auth;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class SessionWebConfiguration implements WebMvcConfigurer {
    private final SessionInterceptor interceptor;

    public SessionWebConfiguration(SessionInterceptor interceptor) {
        this.interceptor = interceptor;
    }
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // /api/v1/ingest 供 Java SDK 直连上报，由 IngestController 按 X-NC-Token 独立鉴权，不走浏览器会话 Cookie
        registry.addInterceptor(interceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/v1/ingest");
    }
}
