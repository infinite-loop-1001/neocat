package com.neocat.spring;

import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.neocat.client.NeoCat;

/**
 * 独立单守护线程定时采集 JVM Heartbeat，随 Spring 容器优雅关闭。
 */
public final class NeoCatHeartbeatScheduler implements AutoCloseable {

    private final ScheduledExecutorService executor;

    private final Runnable sampler;

    private final AtomicBoolean closed;

    public NeoCatHeartbeatScheduler(NeoCatHeartbeatProperties properties) {
        this(TimeUnit.SECONDS.toMillis(Objects.requireNonNull(properties, "properties").getInitialDelaySeconds()),
                TimeUnit.SECONDS.toMillis(properties.getIntervalSeconds()),
                NeoCat::logJvmHeartbeat);
    }

    NeoCatHeartbeatScheduler(long initialDelayMillis, long intervalMillis, Runnable sampler) {
        this.sampler = Objects.requireNonNull(sampler, "sampler");
        this.closed = new AtomicBoolean(false);
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "neocat-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
        long delay = Math.max(0L, initialDelayMillis);
        long period = Math.max(1L, intervalMillis);
        this.executor.scheduleAtFixedRate(this::sampleSafely, delay, period, TimeUnit.MILLISECONDS);
    }

    boolean isClosed() {
        return closed.get() || executor.isShutdown();
    }

    private void sampleSafely() {
        if (closed.get()) {
            return;
        }
        try {
            sampler.run();
        } catch (Throwable ignored) {
            // 心跳采样异常绝不中断调度线程或影响业务。
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        executor.shutdownNow();
        try {
            executor.awaitTermination(1L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
