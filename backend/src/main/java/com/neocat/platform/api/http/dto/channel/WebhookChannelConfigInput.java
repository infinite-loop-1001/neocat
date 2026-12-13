package com.neocat.platform.api.http.dto.channel;

import com.fasterxml.jackson.annotation.JsonCreator;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;

@Schema(name = "WebhookChannelConfigInput", description = "群机器人 Webhook 配置输入（钉钉/飞书）；敏感字段留空表示保留原值")
@Getter
public class WebhookChannelConfigInput {

    @Schema(description = "机器人 Webhook 地址；编辑时留空沿用已保存值")
    private final String webhookUrl;

    @Schema(description = "可选加签密钥；编辑时留空沿用已保存值")
    private final String secret;

    @JsonCreator
    public WebhookChannelConfigInput(String webhookUrl, String secret) {
        this.webhookUrl = webhookUrl;
        this.secret = secret;
    }
}
