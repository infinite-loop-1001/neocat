package com.neocat.spring.logging;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 错误日志自动采集配置（{@code neocat.instrumentation.logging.*}）。
 */
@ConfigurationProperties(prefix = "neocat.instrumentation.logging")
public class NeoCatLoggingProperties {

    /** 默认日志原文最大截断长度。 */
    public static final int DEFAULT_MAX_MESSAGE_LENGTH = 512;

    /** 是否启用自动挂载错误日志 Appender。 */
    private boolean enabled = true;

    /** 排除采集的 Logger 前缀列表；{@code com.neocat} 始终内置强制排除防递归。 */
    private List<String> excludeLoggers = new ArrayList<>(Arrays.asList("com.neocat"));

    /** 写入 tags 的日志原文截断长度上限。 */
    private int maxMessageLength = DEFAULT_MAX_MESSAGE_LENGTH;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public List<String> getExcludeLoggers() {
        return excludeLoggers;
    }

    public void setExcludeLoggers(List<String> excludeLoggers) {
        this.excludeLoggers = Objects.isNull(excludeLoggers)
                ? new ArrayList<>(Arrays.asList("com.neocat"))
                : new ArrayList<>(excludeLoggers);
    }

    public int getMaxMessageLength() {
        return maxMessageLength < 1 ? DEFAULT_MAX_MESSAGE_LENGTH : maxMessageLength;
    }

    public void setMaxMessageLength(int maxMessageLength) {
        this.maxMessageLength = maxMessageLength;
    }
}
