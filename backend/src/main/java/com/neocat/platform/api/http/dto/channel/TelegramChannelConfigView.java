package com.neocat.platform.api.http.dto.channel;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Schema(name = "TelegramChannelConfigView", description = "Telegram 通道脱敏视图，不返回明文 Bot Token")
@Getter
@AllArgsConstructor
public class TelegramChannelConfigView {

    @Schema(description = "是否启用")
    private final boolean enabled;

    @Schema(description = "是否已具备可用凭据")
    private final boolean configured;

    @Schema(description = "是否已保存 Bot Token")
    private final boolean hasBotToken;

    @Schema(description = "目标群组或频道 Chat ID")
    private final String chatId;

    @Schema(description = "可选 API 基础地址")
    private final String apiBaseUrl;
}
