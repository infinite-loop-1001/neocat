package com.neocat.platform.application.channel;

import lombok.Getter;

/**
 * Telegram Bot 配置（存入 {@code nc_channel_config.config_json}）。
 */
@Getter
public class TelegramChannelSettings {

    public static final String DEFAULT_API_BASE_URL = "https://api.telegram.org";

    private final String botToken;

    private final String chatId;

    private final String apiBaseUrl;

    public TelegramChannelSettings(String botToken, String chatId, String apiBaseUrl) {
        this.botToken = botToken;
        this.chatId = chatId;
        this.apiBaseUrl = apiBaseUrl;
    }
}
