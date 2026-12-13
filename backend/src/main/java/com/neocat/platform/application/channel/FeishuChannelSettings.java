package com.neocat.platform.application.channel;

import lombok.Getter;

/**
 * 飞书自定义机器人配置（存入 {@code nc_channel_config.config_json}）。
 */
@Getter
public class FeishuChannelSettings {

    private final String webhookUrl;

    private final String secret;

    public FeishuChannelSettings(String webhookUrl, String secret) {
        this.webhookUrl = webhookUrl;
        this.secret = secret;
    }
}
