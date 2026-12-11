package com.neocat.spring.logging;

import java.util.Objects;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;

/**
 * 在 Log4j2 环境下自动将 {@link NeoCatLog4j2Appender} 挂载至 {@code RootLogger}，
 * 并在容器关闭时卸载停止。
 */
public final class NeoCatLog4j2Installer implements AutoCloseable {

    private final LoggerContext context;

    private final NeoCatLog4j2Appender appender;

    public NeoCatLog4j2Installer(NeoCatLoggingProperties properties) {
        this(resolveContext(), properties);
    }

    NeoCatLog4j2Installer(LoggerContext context, NeoCatLoggingProperties properties) {
        if (Objects.isNull(context)) {
            this.context = null;
            this.appender = null;
            return;
        }
        Configuration configuration = context.getConfiguration();
        if (Objects.isNull(configuration)) {
            this.context = null;
            this.appender = null;
            return;
        }
        LoggerConfig rootConfig = configuration.getRootLogger();
        rootConfig.removeAppender(NeoCatLog4j2Appender.APPENDER_NAME);
        NeoCatLog4j2Appender created = new NeoCatLog4j2Appender(properties);
        created.start();
        configuration.addAppender(created);
        rootConfig.addAppender(created, Level.ERROR, null);
        context.updateLoggers();
        this.context = context;
        this.appender = created;
    }

    boolean isInstalled() {
        return Objects.nonNull(appender) && appender.isStarted();
    }

    @Override
    public void close() {
        if (Objects.nonNull(context) && Objects.nonNull(appender)) {
            Configuration configuration = context.getConfiguration();
            if (Objects.nonNull(configuration)) {
                configuration.getRootLogger().removeAppender(NeoCatLog4j2Appender.APPENDER_NAME);
                context.updateLoggers();
            }
            appender.stop();
        }
    }

    private static LoggerContext resolveContext() {
        try {
            org.apache.logging.log4j.spi.LoggerContext ctx = LogManager.getContext(false);
            return ctx instanceof LoggerContext coreContext ? coreContext : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
