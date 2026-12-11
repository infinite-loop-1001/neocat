package com.neocat.spring.logging;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;
import ch.qos.logback.core.AppenderBase;

/**
 * Logback 错误日志采集 Appender：仅采集 {@link Level#ERROR} 级别，
 * 自动归类为 {@code EVENT("Error", "<异常类名或loggerName>", "ERROR")}。
 */
public final class NeoCatLogbackAppender extends AppenderBase<ILoggingEvent> {

    public static final String APPENDER_NAME = "NEOCAT_ERROR_APPENDER";

    private final List<String> excludeLoggers;

    private final int maxMessageLength;

    public NeoCatLogbackAppender(NeoCatLoggingProperties properties) {
        this(Objects.isNull(properties)
                        ? new ArrayList<>(Arrays.asList("com.neocat"))
                        : properties.getExcludeLoggers(),
                Objects.isNull(properties)
                        ? NeoCatLoggingProperties.DEFAULT_MAX_MESSAGE_LENGTH
                        : properties.getMaxMessageLength());
    }

    public NeoCatLogbackAppender(List<String> excludeLoggers, int maxMessageLength) {
        setName(APPENDER_NAME);
        this.excludeLoggers = Objects.isNull(excludeLoggers)
                ? new ArrayList<>(Arrays.asList("com.neocat"))
                : new ArrayList<>(excludeLoggers);
        this.maxMessageLength = maxMessageLength < 1
                ? NeoCatLoggingProperties.DEFAULT_MAX_MESSAGE_LENGTH : maxMessageLength;
    }

    @Override
    protected void append(ILoggingEvent event) {
        // 最先过滤非 ERROR 级别：99.9% 的常规日志在此直接返回，不触碰 ThreadLocal。
        if (Objects.isNull(event) || !Objects.equals(event.getLevel(), Level.ERROR)) {
            return;
        }
        Throwable throwable = null;
        String fallbackExceptionName = null;
        IThrowableProxy proxy = event.getThrowableProxy();
        if (proxy instanceof ThrowableProxy concrete) {
            throwable = concrete.getThrowable();
            if (Objects.isNull(throwable)) {
                fallbackExceptionName = concrete.getClassName();
            }
        } else if (Objects.nonNull(proxy)) {
            fallbackExceptionName = proxy.getClassName();
        }
        NeoCatErrorLogSupport.record(
                event.getLoggerName(),
                event.getFormattedMessage(),
                throwable,
                fallbackExceptionName,
                excludeLoggers,
                maxMessageLength);
    }
}
