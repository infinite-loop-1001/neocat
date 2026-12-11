package com.neocat.spring.instrumentation;

import java.net.URI;
import java.util.Objects;

/**
 * 生态自动插桩公共安全工具：脱敏、长度截断、MQ 维度命名与时间戳解析。
 *
 * <p>任何辅助方法均不向业务传播异常。
 */
public final class InstrumentationSupport {

    private InstrumentationSupport() {
    }

    public static String truncate(String value, int maxLength) {
        if (Objects.isNull(value)) {
            return "";
        }
        if (maxLength < 1 || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    /**
     * 消费者与延迟节点的统一维度名：{@code <topic>:<group>}；无 group 时退化为 {@code <topic>}。
     */
    public static String formatTopicGroup(String topic, String group) {
        String normalizedTopic = Objects.isNull(topic) || topic.isBlank() ? "unknown" : topic.trim();
        if (Objects.isNull(group) || group.isBlank()) {
            return normalizedTopic;
        }
        return normalizedTopic + ":" + group.trim();
    }

    /**
     * 解析跨 MQ 透传的发送时间戳（epoch millis）；非法或非正数返回 -1。
     */
    public static long parseSendTime(String raw) {
        if (Objects.isNull(raw) || raw.isBlank()) {
            return -1L;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value > 0L ? value : -1L;
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    /**
     * 提取 URL 中的 {@code host[:port]}，剔除用户凭据、路径与查询串。
     */
    public static String extractHostPort(String rawUrl) {
        if (Objects.isNull(rawUrl) || rawUrl.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(rawUrl);
            String host = uri.getHost();
            if (Objects.isNull(host) || host.isBlank()) {
                return "";
            }
            int port = uri.getPort();
            return port > 0 ? host + ":" + port : host;
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }
}
