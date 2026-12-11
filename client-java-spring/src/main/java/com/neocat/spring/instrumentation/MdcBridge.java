package com.neocat.spring.instrumentation;

import java.util.Objects;

import org.slf4j.MDC;
import org.springframework.util.ClassUtils;

/**
 * 可选 SLF4J MDC 桥接：当类路径存在 SLF4J 时同步写入/恢复 {@code traceId}，缺失时安全降级。
 */
public final class MdcBridge {

    private static final boolean SLF4J_PRESENT =
            ClassUtils.isPresent("org.slf4j.MDC", MdcBridge.class.getClassLoader());

    private MdcBridge() {
    }

    /**
     * 写入新的 MDC 值并返回旧值（用于请求结束或异步移交时恢复，不误删业务已有 MDC）。
     */
    public static String putAndCapturePrevious(String key, String value) {
        if (!SLF4J_PRESENT || Objects.isNull(key) || key.isBlank() || Objects.isNull(value) || value.isBlank()) {
            return null;
        }
        try {
            return Slf4jDelegate.putAndCapturePrevious(key, value);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 恢复或移除 MDC 键。
     */
    public static void restore(String key, String previousValue) {
        if (!SLF4J_PRESENT || Objects.isNull(key) || key.isBlank()) {
            return;
        }
        try {
            Slf4jDelegate.restore(key, previousValue);
        } catch (Throwable ignored) {
            // MDC 清理失败不影响业务。
        }
    }

    private static final class Slf4jDelegate {

        private Slf4jDelegate() {
        }

        private static String putAndCapturePrevious(String key, String value) {
            String previous = MDC.get(key);
            MDC.put(key, value);
            return previous;
        }

        private static void restore(String key, String previousValue) {
            if (Objects.isNull(previousValue)) {
                MDC.remove(key);
            } else {
                MDC.put(key, previousValue);
            }
        }
    }
}
