package com.neocat.spring.logging;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.message.Message;

/**
 * Log4j2 错误日志采集 Appender：仅采集 {@code ERROR} 及以上级别（{@code ERROR} / {@code FATAL}）。
 */
public final class NeoCatLog4j2Appender extends AbstractAppender {

    public static final String APPENDER_NAME = "NEOCAT_LOG4J2_ERROR_APPENDER";

    private final List<String> excludeLoggers;

    private final int maxMessageLength;

    public NeoCatLog4j2Appender(NeoCatLoggingProperties properties) {
        this(Objects.isNull(properties)
                        ? new ArrayList<>(Arrays.asList("com.neocat"))
                        : properties.getExcludeLoggers(),
                Objects.isNull(properties)
                        ? NeoCatLoggingProperties.DEFAULT_MAX_MESSAGE_LENGTH
                        : properties.getMaxMessageLength());
    }

    public NeoCatLog4j2Appender(List<String> excludeLoggers, int maxMessageLength) {
        super(APPENDER_NAME, null, null, true, Property.EMPTY_ARRAY);
        this.excludeLoggers = Objects.isNull(excludeLoggers)
                ? new ArrayList<>(Arrays.asList("com.neocat"))
                : new ArrayList<>(excludeLoggers);
        this.maxMessageLength = maxMessageLength < 1
                ? NeoCatLoggingProperties.DEFAULT_MAX_MESSAGE_LENGTH : maxMessageLength;
    }

    @Override
    public void append(LogEvent event) {
        // 最先过滤非 ERROR/FATAL 级别，快速路径零分配、不触碰 ThreadLocal。
        if (Objects.isNull(event) || Objects.isNull(event.getLevel())
                || !event.getLevel().isMoreSpecificThan(Level.ERROR)) {
            return;
        }
        Message message = event.getMessage();
        String formatted = Objects.isNull(message) ? "" : message.getFormattedMessage();
        NeoCatErrorLogSupport.record(
                event.getLoggerName(),
                formatted,
                event.getThrown(),
                null,
                excludeLoggers,
                maxMessageLength);
    }
}
