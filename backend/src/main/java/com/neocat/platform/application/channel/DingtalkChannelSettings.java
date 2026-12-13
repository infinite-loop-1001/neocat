package com.neocat.platform.application.channel;

import lombok.Getter;

/**
 * 钉钉自定义机器人配置（存入 {@code nc_channel_config.config_json}）。
 */
@Getter
public class DingtalkChannelSettings {

    private final String webhookUrl;

    private final String secret;

    public DingtalkChannelSettings(String webhookUrl, String secret) {
        this.webhookUrl = webhookUrl;
        this.secret = secret;
    }
}
