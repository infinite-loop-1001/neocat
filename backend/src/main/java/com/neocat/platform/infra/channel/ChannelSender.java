package com.neocat.platform.infra.channel;

import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.domain.channel.ChannelType;
import java.util.List;

/**
 * 单个外部通道发送策略接口。
 */
public interface ChannelSender {

    ChannelType type();

    ChannelDeliveryResult send(String configJson, String subject, String content,
                               List<String> recipients, long timeoutMs);
}
