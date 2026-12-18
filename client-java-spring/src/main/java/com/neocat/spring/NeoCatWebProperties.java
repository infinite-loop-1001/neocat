package com.neocat.spring;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Spring 接入配置（前缀 {@code neocat.web}）。
 *
 * <p>白名单分两层：本类的 {@code exclude-patterns} 是路径级的整体排除（例如健康检查、
 * 静态资源），{@link NeoCatWebInterceptor} 的 {@code skip-predicate} 是请求级的精细判断
 * （例如某个 Header 存在时不记录）。
 */
@ConfigurationProperties(prefix = "neocat.web")
public class NeoCatWebProperties {

    /** 是否注册拦截器；关闭后完全不产生 URL 记录。 */
    private boolean enabled = true;

    /** 拦截的路径模式；留空表示不过滤（等价于 {@code /**}），仅受白名单限制。 */
    private List<String> includePatterns = new ArrayList<>(Arrays.asList("/**"));

    /** 白名单：不产生记录的路径模式。 */
    private List<String> excludePatterns = new ArrayList<>(Arrays.asList(
            "/actuator/**",
            "/error",
            "/favicon.ico",
            "/v3/api-docs/**",
            "/swagger-ui/**"));

    /** 记录的 category，默认 {@code URL}（技术设计 04 §3.2）。 */
    private String category = "URL";

    /**
     * 请求级白名单：请求带任一配置的 Header 时跳过记录。
     *
     * <p>用于业务自定的「这条链路不观测」标记，例如内部探活请求或压测流量；
     * 路径级排除请用 {@code exclude-patterns}，那条路径根本不会进入拦截器。
     */
    private List<String> excludeHeaders = new ArrayList<>(Arrays.asList("X-NeoCat-Skip"));

    /** 拦截器顺序：默认先于业务拦截器执行，保证异常也能被记录。 */
    private int order = NeoCatWebInterceptor.ORDER;

    /** 是否将当前 TraceId 同步写入 SLF4J MDC（便于业务日志关联）。 */
    private boolean mdcEnabled = true;

    /** 写入 SLF4J MDC 的 TraceId 键名，默认 {@code neocat.traceId}。 */
    private String mdcTraceIdKey = "neocat.traceId";

    /** 写入 SLF4J MDC 的 MessageTree ID 键名，默认 {@code neocat.messageId}。 */
    private String mdcMessageIdKey = "neocat.messageId";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getIncludePatterns() {
        return includePatterns;
    }

    public void setIncludePatterns(List<String> includePatterns) {
        this.includePatterns = includePatterns;
    }

    public List<String> getExcludePatterns() {
        return excludePatterns;
    }

    public void setExcludePatterns(List<String> excludePatterns) {
        this.excludePatterns = excludePatterns;
    }

    public String getCategory() {
        return category;
    }

    public void setCategory(String category) {
        this.category = category;
    }

    public List<String> getExcludeHeaders() {
        return excludeHeaders;
    }

    public void setExcludeHeaders(List<String> excludeHeaders) {
        this.excludeHeaders = excludeHeaders;
    }

    public int getOrder() {
        return order;
    }

    public void setOrder(int order) {
        this.order = order;
    }

    public boolean isMdcEnabled() {
        return mdcEnabled;
    }

    public void setMdcEnabled(boolean mdcEnabled) {
        this.mdcEnabled = mdcEnabled;
    }

    public String getMdcTraceIdKey() {
        return mdcTraceIdKey;
    }

    public void setMdcTraceIdKey(String mdcTraceIdKey) {
        this.mdcTraceIdKey = mdcTraceIdKey;
    }

    public String getMdcMessageIdKey() {
        return mdcMessageIdKey;
    }

    public void setMdcMessageIdKey(String mdcMessageIdKey) {
        this.mdcMessageIdKey = mdcMessageIdKey;
    }
}
