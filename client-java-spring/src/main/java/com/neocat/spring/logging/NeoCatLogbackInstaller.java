package com.neocat.spring.logging;

import java.util.Objects;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import org.slf4j.ILoggerFactory;
import org.slf4j.LoggerFactory;

/**
 * 在 Logback 环境下自动将 {@link NeoCatLogbackAppender} 挂载到 {@code ROOT} Logger，
 * 并在容器关闭时卸载停止。
 */
public final class NeoCatLogbackInstaller implements AutoCloseable {

    private final Logger rootLogger;

    private final NeoCatLogbackAppender appender;

    public NeoCatLogbackInstaller(NeoCatLoggingProperties properties) {
        this(resolveContext(), properties);
    }

    NeoCatLogbackInstaller(LoggerContext context, NeoCatLoggingProperties properties) {
        if (Objects.isNull(context)) {
            this.rootLogger = null;
            this.appender = null;
            return;
        }
        Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        if (Objects.nonNull(root.getAppender(NeoCatLogbackAppender.APPENDER_NAME))) {
            root.detachAppender(NeoCatLogbackAppender.APPENDER_NAME);
        }
        NeoCatLogbackAppender created = new NeoCatLogbackAppender(properties);
        created.setContext(context);
        created.start();
        root.addAppender(created);
        this.rootLogger = root;
        this.appender = created;
    }

    boolean isInstalled() {
        return Objects.nonNull(appender) && appender.isStarted();
    }

    @Override
    public void close() {
        if (Objects.nonNull(rootLogger) && Objects.nonNull(appender)) {
            rootLogger.detachAppender(appender);
            appender.stop();
        }
    }

    private static LoggerContext resolveContext() {
        try {
            ILoggerFactory factory = LoggerFactory.getILoggerFactory();
            return factory instanceof LoggerContext context ? context : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
