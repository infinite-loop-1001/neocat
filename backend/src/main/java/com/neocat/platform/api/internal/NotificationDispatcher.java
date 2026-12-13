package com.neocat.platform.api.internal;

import java.util.List;
import org.springframework.modulith.NamedInterface;

/**
 * 跨模块外部通知投递入口：由 {@code platform} 模块内部解析通道凭据并执行投递，
 * 避免凭据离开 {@code platform} 模块。
 */
@NamedInterface("internal")
public interface NotificationDispatcher {

    ChannelDeliveryResult send(String channel, String subject, String content,
                               List<String> recipients, long timeoutMs);
}
