package com.neocat.platform.api.http.dto.profile;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.neocat.platform.api.http.dto.channel.EmailChannelConfigInput;
import com.neocat.platform.api.http.dto.channel.TelegramChannelConfigInput;
import com.neocat.platform.api.http.dto.channel.WebhookChannelConfigInput;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;

@Schema(name = "ChannelsRequest", description = "通知通道开关与可选凭据；未启用的通道不出现在告警可选通道中")
@Getter
public class ChannelsRequest {

    @Schema(description = "邮件通道是否启用")
    private final boolean email;

    @Schema(description = "钉钉通道是否启用")
    private final boolean dingtalk;

    @Schema(description = "飞书通道是否启用")
    private final boolean feishu;

    @Schema(description = "Telegram 通道是否启用")
    private final boolean telegram;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "邮件通道 SMTP 配置（可选，仅管理员保存时传入）")
    private final EmailChannelConfigInput emailConfig;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "钉钉群机器人配置（可选，仅管理员保存时传入）")
    private final WebhookChannelConfigInput dingtalkConfig;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "飞书群机器人配置（可选，仅管理员保存时传入）")
    private final WebhookChannelConfigInput feishuConfig;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(description = "Telegram Bot 配置（可选，仅管理员保存时传入）")
    private final TelegramChannelConfigInput telegramConfig;

    public ChannelsRequest(boolean email, boolean dingtalk, boolean feishu) {
        this(email, dingtalk, feishu, false, null, null, null, null);
    }

    public ChannelsRequest(boolean email, boolean dingtalk, boolean feishu, boolean telegram) {
        this(email, dingtalk, feishu, telegram, null, null, null, null);
    }

    @JsonCreator
    public ChannelsRequest(boolean email, boolean dingtalk, boolean feishu, boolean telegram,
                           EmailChannelConfigInput emailConfig,
                           WebhookChannelConfigInput dingtalkConfig,
                           WebhookChannelConfigInput feishuConfig,
                           TelegramChannelConfigInput telegramConfig) {
        this.email = email;
        this.dingtalk = dingtalk;
        this.feishu = feishu;
        this.telegram = telegram;
        this.emailConfig = emailConfig;
        this.dingtalkConfig = dingtalkConfig;
        this.feishuConfig = feishuConfig;
        this.telegramConfig = telegramConfig;
    }
}
