package com.neocat.platform.api.http.dto.channel;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Schema(name = "WebhookChannelConfigView", description = "群机器人通道脱敏视图，不返回明文 Webhook 与密钥")
@Getter
@AllArgsConstructor
public class WebhookChannelConfigView {

    @Schema(description = "是否启用")
    private final boolean enabled;

    @Schema(description = "是否已具备可用凭据")
    private final boolean configured;

    @Schema(description = "是否已保存 Webhook 地址")
    private final boolean hasWebhookUrl;

    @Schema(description = "是否已保存加签密钥")
    private final boolean hasSecret;
}
