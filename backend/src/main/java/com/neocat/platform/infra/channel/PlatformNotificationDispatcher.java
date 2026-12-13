package com.neocat.platform.infra.channel;

import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.api.internal.NotificationDispatcher;
import com.neocat.platform.application.channel.ChannelTestGateway;
import com.neocat.platform.domain.channel.ChannelConfig;
import com.neocat.platform.domain.channel.ChannelConfigRepository;
import com.neocat.platform.domain.channel.ChannelType;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * 外部通知统一分发器：仅在 {@code platform} 模块内部解析凭据并委派具体通道发送器。
 */
@Component
public class PlatformNotificationDispatcher implements NotificationDispatcher, ChannelTestGateway {

    private final ChannelConfigRepository repository;

    private final Map<ChannelType, ChannelSender> senders;

    public PlatformNotificationDispatcher(ChannelConfigRepository repository, List<ChannelSender> senders) {
        this.repository = repository;
        this.senders = senders.stream().collect(Collectors.toMap(
                ChannelSender::type,
                Function.identity(),
                (left, right) -> {
                    throw new IllegalStateException("重复通道发送器：" + left.type());
                }));
    }

    @Override
    public ChannelDeliveryResult send(String channel, String subject, String content,
                                      List<String> recipients, long timeoutMs) {
        ChannelType type = parseType(channel);
        if (Objects.isNull(type)) {
            return ChannelDeliveryResult.failure("未知通知通道：" + channel);
        }
        ChannelConfig config = findConfig(type);
        if (Objects.isNull(config) || !config.isEnabled() || StringUtils.isBlank(config.getConfig())) {
            return ChannelDeliveryResult.failure("通道未启用或未配置：" + type.name());
        }
        return dispatchWithConfig(type, config.getConfig(), subject, content, recipients, timeoutMs);
    }

    /**
     * 管理员连通性测试：只要已保存有效凭据即可测试，不要求先打开全局启用开关。
     */
    @Override
    public ChannelDeliveryResult testChannel(ChannelType type, String subject, String content,
                                             List<String> recipients, long timeoutMs) {
        ChannelConfig config = findConfig(type);
        if (Objects.isNull(config) || StringUtils.isBlank(config.getConfig())) {
            return ChannelDeliveryResult.failure("该通道尚未保存配置，无法测试发送");
        }
        return dispatchWithConfig(type, config.getConfig(), subject, content, recipients, timeoutMs);
    }

    private ChannelDeliveryResult dispatchWithConfig(ChannelType type, String configJson, String subject,
                                                     String content, List<String> recipients, long timeoutMs) {
        ChannelSender sender = senders.get(type);
        if (Objects.isNull(sender)) {
            return ChannelDeliveryResult.failure("通道发送器未注册：" + type.name());
        }
        return sender.send(configJson, subject, content, recipients, timeoutMs);
    }

    private ChannelConfig findConfig(ChannelType type) {
        return repository.findAll().stream()
                .filter(item -> Objects.equals(item.getType(), type))
                .findFirst()
                .orElse(null);
    }

    private ChannelType parseType(String channel) {
        if (StringUtils.isBlank(channel)) {
            return null;
        }
        try {
            return ChannelType.valueOf(channel);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
