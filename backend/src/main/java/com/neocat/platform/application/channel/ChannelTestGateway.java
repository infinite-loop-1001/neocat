package com.neocat.platform.application.channel;

import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.domain.channel.ChannelType;
import java.util.List;

/**
 * 通道连通性测试端口，由基础设施层分发器实现。
 */
public interface ChannelTestGateway {

    ChannelDeliveryResult testChannel(ChannelType type, String subject, String content,
                                      List<String> recipients, long timeoutMs);
}
