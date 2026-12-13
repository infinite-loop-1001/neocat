package com.neocat.platform.api.http.dto.channel;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Schema(name = "ChannelConfigsResponse", description = "管理员可见的通道脱敏配置集合")
@Getter
@AllArgsConstructor
public class ChannelConfigsResponse {

    @Schema(description = "邮件通道配置")
    private final EmailChannelConfigView email;

    @Schema(description = "钉钉通道配置")
    private final WebhookChannelConfigView dingtalk;

    @Schema(description = "飞书通道配置")
    private final WebhookChannelConfigView feishu;

    @Schema(description = "Telegram 通道配置")
    private final TelegramChannelConfigView telegram;
}
