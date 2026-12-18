package com.neocat.spring;

import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.lang.Nullable;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

import com.neocat.client.NeoCat;
import com.neocat.client.Transaction;
import com.neocat.spring.instrumentation.MdcBridge;

/**
 * Spring MVC 入口拦截器：每个进来的 HTTP 请求变成一条 {@code URL} Transaction
 * （技术设计 04 §8.2 的 {@code try / catch / finally} 写法在框架里的等价物）。
 *
 * <p>等价关系（用户在业务里手写的写法 → 框架回调）：
 * <pre>{@code
 * Transaction t = NeoCat.newTransaction("URL", name); // preHandle
 * try {
 *     return handler.handle(request, response);      // 后续拦截器 + 控制器
 * } catch (Exception e) {
 *     t.setStatus(e);                                // afterCompletion 的 ex
 * } finally {
 *     t.complete();                                  // afterCompletion 末行
 * }
 * }</pre>
 *
 * <p>{@code afterCompletion} 的 {@code ex} 只覆盖「异常冒泡到 MVC」的情况；
 * 已经被 {@code @ExceptionHandler} 或 {@code /error} 消化掉的失败只剩响应码可判断，
 * 因此状态码 ≥ 400 时同样记为失败。
 *
 * <p>三条纪律：
 * <ol>
 *   <li>打点绝不改变请求结果：本类任何分支都不改写响应、不吞业务异常；</li>
 *   <li>记录失败绝不影响业务：{@code complete()} 与框架回调内的异常都被吞掉；</li>
 *   <li>重复分发不重复计数：只在 {@code REQUEST} 分发上建 Transaction，
 *       异步与错误页转发沿用同一个实例。</li>
 * </ol>
 *
 * <p>白名单分两层：路径级排除由 {@link NeoCatWebProperties#getExcludePatterns()} 交给
 * MVC 匹配（不进拦截器）；请求级排除看 {@link NeoCatWebProperties#getExcludeHeaders()}，
 * 请求带任一配置的 Header 时跳过，用于业务自定的「这条链路不观测」标记。
 */
public final class NeoCatWebInterceptor implements AsyncHandlerInterceptor {

    /**
     * 请求属性名：当前请求的 Transaction，业务可取出补充子节点或改写状态。
     */
    public static final String TRANSACTION_ATTRIBUTE = "neocat.transaction";

    /**
     * 默认 SLF4J MDC TraceId 键名。
     */
    public static final String DEFAULT_MDC_TRACE_ID_KEY = "neocat.traceId";

    /**
     * 默认 SLF4J MDC MessageTree ID 键名。
     */
    public static final String DEFAULT_MDC_MESSAGE_ID_KEY = "neocat.messageId";

    private static final String MDC_ACTIVE_ATTRIBUTE = "neocat.mdc.active";

    private static final String MDC_PREVIOUS_ATTRIBUTE = "neocat.mdc.previous";

    private static final String MDC_MESSAGE_ID_ACTIVE_ATTRIBUTE = "neocat.mdc.messageId.active";

    private static final String MDC_MESSAGE_ID_PREVIOUS_ATTRIBUTE = "neocat.mdc.messageId.previous";

    /**
     * 拦截器在 MVC 中的顺序：先于业务拦截器，保证它们抛出的异常也被记录。
     */
    public static final int ORDER = Integer.MIN_VALUE;

    private final String category;

    private final List<String> excludeHeaders;

    private final boolean mdcEnabled;

    private final String mdcTraceIdKey;

    private final String mdcMessageIdKey;

    public NeoCatWebInterceptor(NeoCatWebProperties properties) {
        this(properties.getCategory(), properties.getExcludeHeaders(),
                properties.isMdcEnabled(), properties.getMdcTraceIdKey(), properties.getMdcMessageIdKey());
    }

    public NeoCatWebInterceptor(String category, List<String> excludeHeaders) {
        this(category, excludeHeaders, true, DEFAULT_MDC_TRACE_ID_KEY, DEFAULT_MDC_MESSAGE_ID_KEY);
    }

    public NeoCatWebInterceptor(String category, List<String> excludeHeaders,
                                boolean mdcEnabled, String mdcTraceIdKey) {
        this(category, excludeHeaders, mdcEnabled, mdcTraceIdKey, DEFAULT_MDC_MESSAGE_ID_KEY);
    }

    public NeoCatWebInterceptor(String category, List<String> excludeHeaders,
                                boolean mdcEnabled, String mdcTraceIdKey, String mdcMessageIdKey) {
        this.category = Objects.isNull(category) || category.isBlank() ? "URL" : category;
        this.excludeHeaders = Objects.isNull(excludeHeaders)
                ? new ArrayList<>()
                : new ArrayList<>(excludeHeaders);
        this.mdcEnabled = mdcEnabled;
        this.mdcTraceIdKey = Objects.isNull(mdcTraceIdKey) || mdcTraceIdKey.isBlank()
                ? DEFAULT_MDC_TRACE_ID_KEY : mdcTraceIdKey.trim();
        this.mdcMessageIdKey = Objects.isNull(mdcMessageIdKey) || mdcMessageIdKey.isBlank()
                ? DEFAULT_MDC_MESSAGE_ID_KEY : mdcMessageIdKey.trim();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!Objects.equals(request.getDispatcherType(), DispatcherType.REQUEST)) {
            return true;
        }
        if (Objects.nonNull(request.getAttribute(TRANSACTION_ATTRIBUTE))) {
            return true;
        }
        if (skipped(request)) {
            NeoCat.clearTrace();
            return true;
        }
        NeoCat.extractTrace(name -> readHeader(request, name));
        Transaction transaction = NeoCat.newTransaction(category, nameOf(request));
        request.setAttribute(TRANSACTION_ATTRIBUTE, transaction);
        bindMdc(request);
        return true;
    }

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest request, HttpServletResponse response,
                                               Object handler) {
        restoreMdc(request);
        NeoCat.detachTrace();
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, @Nullable Exception ex) {
        Object value = request.getAttribute(TRANSACTION_ATTRIBUTE);
        if (!(value instanceof Transaction transaction)) {
            return;
        }
        request.removeAttribute(TRANSACTION_ATTRIBUTE);
        try {
            if (Objects.nonNull(ex)) {
                transaction.setStatus(ex);
            } else if (response.getStatus() >= 400) {
                // 异常已被 @ExceptionHandler / ErrorController 消化，只剩响应码可判断。
                transaction.setStatus(Transaction.FAILURE);
            }
            transaction.complete();
        } catch (Throwable ignored) {
            // 记录失败绝不影响业务（SDK 契约）
        } finally {
            restoreMdc(request);
            NeoCat.clearTrace();
        }
    }

    /**
     * 当前请求的 Transaction；未观测（被白名单跳过）时返回 null。
     */
    @Nullable
    public static Transaction currentTransaction(HttpServletRequest request) {
        Object value = request.getAttribute(TRANSACTION_ATTRIBUTE);
        return value instanceof Transaction transaction ? transaction : null;
    }

    private void bindMdc(HttpServletRequest request) {
        if (!mdcEnabled) {
            return;
        }
        String traceId = NeoCat.currentTraceId();
        if (!traceId.isBlank()) {
            String previous = MdcBridge.putAndCapturePrevious(mdcTraceIdKey, traceId);
            request.setAttribute(MDC_ACTIVE_ATTRIBUTE, Boolean.TRUE);
            if (Objects.nonNull(previous)) {
                request.setAttribute(MDC_PREVIOUS_ATTRIBUTE, previous);
            }
        }
        String messageId = NeoCat.currentMessageId();
        if (!messageId.isBlank()) {
            String previousMessageId = MdcBridge.putAndCapturePrevious(mdcMessageIdKey, messageId);
            request.setAttribute(MDC_MESSAGE_ID_ACTIVE_ATTRIBUTE, Boolean.TRUE);
            if (Objects.nonNull(previousMessageId)) {
                request.setAttribute(MDC_MESSAGE_ID_PREVIOUS_ATTRIBUTE, previousMessageId);
            }
        }
    }

    private void restoreMdc(HttpServletRequest request) {
        if (Boolean.TRUE.equals(request.getAttribute(MDC_ACTIVE_ATTRIBUTE))) {
            request.removeAttribute(MDC_ACTIVE_ATTRIBUTE);
            Object previous = request.getAttribute(MDC_PREVIOUS_ATTRIBUTE);
            request.removeAttribute(MDC_PREVIOUS_ATTRIBUTE);
            MdcBridge.restore(mdcTraceIdKey, previous instanceof String value ? value : null);
        }
        if (Boolean.TRUE.equals(request.getAttribute(MDC_MESSAGE_ID_ACTIVE_ATTRIBUTE))) {
            request.removeAttribute(MDC_MESSAGE_ID_ACTIVE_ATTRIBUTE);
            Object previousMessageId = request.getAttribute(MDC_MESSAGE_ID_PREVIOUS_ATTRIBUTE);
            request.removeAttribute(MDC_MESSAGE_ID_PREVIOUS_ATTRIBUTE);
            MdcBridge.restore(mdcMessageIdKey, previousMessageId instanceof String value ? value : null);
        }
    }

    private boolean skipped(HttpServletRequest request) {
        for (String header : excludeHeaders) {
            if (Objects.nonNull(request.getHeader(header))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 记录名：{@code "METHOD /route/template"}。
     *
     * <p>优先使用 Spring MVC 匹配出的路由模板（如 {@code /api/orgs/{id}}），避免路径参数造成高基数；
     * 未命中路由模板（如静态资源或无路由属性的直调场景）时回退为不含查询串的请求 URI。
     */
    @Nullable
    private static String readHeader(HttpServletRequest request, String name) {
        Enumeration<String> values = request.getHeaders(name);
        if (Objects.isNull(values) || !values.hasMoreElements()) {
            return request.getHeader(name);
        }
        String first = values.nextElement();
        if (!values.hasMoreElements()) {
            return first;
        }
        StringBuilder merged = new StringBuilder(Objects.requireNonNullElse(first, ""));
        while (values.hasMoreElements()) {
            String next = values.nextElement();
            if (Objects.nonNull(next) && !next.isBlank()) {
                if (!merged.isEmpty()) {
                    merged.append(',');
                }
                merged.append(next.trim());
            }
        }
        return merged.toString();
    }

    private String nameOf(HttpServletRequest request) {
        Object bestPattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (bestPattern instanceof String pattern && !pattern.isBlank()) {
            return request.getMethod() + " " + pattern;
        }
        String uri = Objects.requireNonNullElse(request.getRequestURI(), "/");
        int query = uri.indexOf('?');
        return request.getMethod() + " " + (query < 0 ? uri : uri.substring(0, query));
    }
}
