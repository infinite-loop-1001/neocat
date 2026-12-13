package com.neocat.platform.api.internal;

import lombok.Getter;
import org.springframework.modulith.NamedInterface;

/**
 * 单次外部通道投递结果；错误摘要已脱敏，不含任何密钥或 Webhook 地址。
 */
@NamedInterface("internal")
@Getter
public class ChannelDeliveryResult {

    private final boolean delivered;

    private final String errorSummary;

    private ChannelDeliveryResult(boolean delivered, String errorSummary) {
        this.delivered = delivered;
        this.errorSummary = errorSummary;
    }

    public static ChannelDeliveryResult success() {
        return new ChannelDeliveryResult(true, "");
    }

    public static ChannelDeliveryResult failure(String errorSummary) {
        return new ChannelDeliveryResult(false, errorSummary);
    }
}
