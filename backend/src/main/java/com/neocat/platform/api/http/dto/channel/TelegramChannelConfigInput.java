package com.neocat.platform.api.http.dto.channel;

import com.fasterxml.jackson.annotation.JsonCreator;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;

@Schema(name = "TelegramChannelConfigInput", description = "Telegram Bot 配置输入；botToken 留空表示保留原值")
@Getter
public class TelegramChannelConfigInput {

    @Schema(description = "Telegram Bot Token；编辑时留空沿用已保存值")
    private final String botToken;

    @Schema(description = "目标群组或频道 Chat ID")
    private final String chatId;

    @Schema(description = "可选 API 基础地址，默认 https://api.telegram.org")
    private final String apiBaseUrl;

    @JsonCreator
    public TelegramChannelConfigInput(String botToken, String chatId, String apiBaseUrl) {
        this.botToken = botToken;
        this.chatId = chatId;
        this.apiBaseUrl = apiBaseUrl;
    }
}
