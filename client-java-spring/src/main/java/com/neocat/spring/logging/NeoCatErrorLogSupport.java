package com.neocat.spring.logging;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.neocat.client.NeoCat;
import com.neocat.spring.instrumentation.InstrumentationSupport;

/**
 * Logback / Log4j2 共享的错误日志采集内核与双重防递归守卫。
 *
 * <p>防递归顺序：
 * <ol>
 *   <li>调用方先在 Appender 入口过滤非 {@code ERROR} 级别（零分配快速路径）；</li>
 *   <li>本类先检查 {@code com.neocat} 及配置的排除前缀（不触碰 {@link ThreadLocal}）；</li>
 *   <li>再检查线程局部重入标志 {@code IN_APPENDER}，{@code finally} 必调 {@code remove()} 防止线程池内存泄漏。</li>
 * </ol>
 */
public final class NeoCatErrorLogSupport {

    static final String CATEGORY_ERROR = "Error";

    private static final String INTERNAL_PREFIX = "com.neocat";

    private static final int MAX_NAME_LENGTH = 256;

    private static final ThreadLocal<Boolean> IN_APPENDER = new ThreadLocal<>();

    private NeoCatErrorLogSupport() {
    }

    public static void record(String loggerName, String formattedMessage, Throwable throwable,
                              String fallbackExceptionName, List<String> excludePrefixes,
                              int maxMessageLength) {
        if (isExcluded(loggerName, excludePrefixes)) {
            return;
        }
        if (Boolean.TRUE.equals(IN_APPENDER.get())) {
            return;
        }
        IN_APPENDER.set(Boolean.TRUE);
        try {
            String normalizedLogger = Objects.isNull(loggerName) || loggerName.isBlank()
                    ? "ROOT" : InstrumentationSupport.truncate(loggerName.trim(), MAX_NAME_LENGTH);
            String truncatedMessage = InstrumentationSupport.truncate(
                    formattedMessage, maxMessageLength < 1 ? NeoCatLoggingProperties.DEFAULT_MAX_MESSAGE_LENGTH : maxMessageLength);
            Map<String, String> tags = new LinkedHashMap<>();
            tags.put("logger", normalizedLogger);
            if (!truncatedMessage.isBlank()) {
                tags.put("log.message", truncatedMessage);
            }
            if (Objects.nonNull(throwable)) {
                String exceptionName = InstrumentationSupport.truncate(
                        throwable.getClass().getName(), MAX_NAME_LENGTH);
                NeoCat.logError(CATEGORY_ERROR, exceptionName, throwable, tags);
            } else if (Objects.nonNull(fallbackExceptionName) && !fallbackExceptionName.isBlank()) {
                String exceptionName = InstrumentationSupport.truncate(
                        fallbackExceptionName.trim(), MAX_NAME_LENGTH);
                NeoCat.logError(CATEGORY_ERROR, exceptionName, truncatedMessage, tags);
            } else {
                // 严禁用动态日志原文当 Name（防高基数），以 loggerName 归类，原文截断放 tags。
                NeoCat.logError(CATEGORY_ERROR, normalizedLogger, truncatedMessage, tags);
            }
        } catch (Throwable ignored) {
            // 监控日志采集绝不影响业务日志打印。
        } finally {
            IN_APPENDER.remove();
        }
    }

    static boolean isExcluded(String loggerName, List<String> excludePrefixes) {
        if (Objects.isNull(loggerName) || loggerName.isBlank()) {
            return false;
        }
        if (matchesPrefix(loggerName, INTERNAL_PREFIX)) {
            return true;
        }
        if (Objects.isNull(excludePrefixes)) {
            return false;
        }
        for (String prefix : excludePrefixes) {
            if (Objects.nonNull(prefix) && !prefix.isBlank() && matchesPrefix(loggerName, prefix.trim())) {
                return true;
            }
        }
        return false;
    }

    static boolean isInsideAppender() {
        return Boolean.TRUE.equals(IN_APPENDER.get());
    }

    private static boolean matchesPrefix(String loggerName, String prefix) {
        return Objects.equals(loggerName, prefix)
                || loggerName.startsWith(prefix + ".")
                || loggerName.startsWith(prefix + "$");
    }
}
