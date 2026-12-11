package com.neocat.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JVM Heartbeat 定时采集配置（{@code neocat.heartbeat.*}）。
 */
@ConfigurationProperties(prefix = "neocat.heartbeat")
public class NeoCatHeartbeatProperties {

    /** 默认采集周期（秒）。 */
    public static final long DEFAULT_INTERVAL_SECONDS = 60L;

    /** 默认首次延迟（秒）。 */
    public static final long DEFAULT_INITIAL_DELAY_SECONDS = 5L;

    /** 是否开启定时 JVM Heartbeat 采样。 */
    private boolean enabled = true;

    /** 定时采样周期（秒），非正数回退 60 秒。 */
    private long intervalSeconds = DEFAULT_INTERVAL_SECONDS;

    /** 首次采样延迟（秒），负数钳位到 0。 */
    private long initialDelaySeconds = DEFAULT_INITIAL_DELAY_SECONDS;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getIntervalSeconds() {
        return intervalSeconds < 1L ? DEFAULT_INTERVAL_SECONDS : intervalSeconds;
    }

    public void setIntervalSeconds(long intervalSeconds) {
        this.intervalSeconds = intervalSeconds;
    }

    public long getInitialDelaySeconds() {
        return Math.max(0L, initialDelaySeconds);
    }

    public void setInitialDelaySeconds(long initialDelaySeconds) {
        this.initialDelaySeconds = initialDelaySeconds;
    }
}
