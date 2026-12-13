package com.neocat.platform.api.http.convert;

import com.google.common.collect.Lists;
import com.neocat.platform.api.http.dto.channel.ChannelConfigsResponse;
import com.neocat.platform.api.http.dto.channel.EmailChannelConfigInput;
import com.neocat.platform.api.http.dto.channel.EmailChannelConfigView;
import com.neocat.platform.api.http.dto.channel.TelegramChannelConfigInput;
import com.neocat.platform.api.http.dto.channel.TelegramChannelConfigView;
import com.neocat.platform.api.http.dto.channel.WebhookChannelConfigInput;
import com.neocat.platform.api.http.dto.channel.WebhookChannelConfigView;
import com.neocat.platform.api.http.dto.profile.ChannelsRequest;
import com.neocat.platform.api.http.dto.profile.ProfileResponse;
import com.neocat.platform.api.http.dto.profile.SlowThresholdsRequest;
import com.neocat.platform.application.channel.ChannelConfigCodec;
import com.neocat.platform.application.channel.DingtalkChannelSettings;
import com.neocat.platform.application.channel.EmailChannelSettings;
import com.neocat.platform.application.channel.FeishuChannelSettings;
import com.neocat.platform.application.channel.TelegramChannelSettings;
import com.neocat.platform.domain.channel.ChannelConfig;
import com.neocat.platform.domain.channel.ChannelType;
import com.neocat.platform.domain.init.InitRequest;
import com.neocat.platform.domain.profile.PlatformProfile;
import com.neocat.platform.domain.profile.SlowThresholds;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import org.apache.commons.lang3.StringUtils;
import org.springframework.lang.Nullable;

public final class PlatformConvert {
    private PlatformConvert() {
    }

    public static InitRequest init(com.neocat.platform.api.http.dto.init.InitRequest request) {
        return new InitRequest(ZoneId.of(request.getTimezone()),
                request.getAdminUsername(), request.getAdminPassword());
    }

    public static SlowThresholds thresholds(SlowThresholdsRequest request) {
        return new SlowThresholds(request.getUrl(), request.getSql(), request.getCall(), request.getCache());
    }

    public static List<ChannelConfig> channels(ChannelsRequest request) {
        return List.of(
                new ChannelConfig(ChannelType.EMAIL, request.isEmail(), null),
                new ChannelConfig(ChannelType.DINGTALK, request.isDingtalk(), null),
                new ChannelConfig(ChannelType.FEISHU, request.isFeishu(), null),
                new ChannelConfig(ChannelType.TELEGRAM, request.isTelegram(), null));
    }

    @Nullable
    public static EmailChannelSettings emailSettings(@Nullable EmailChannelConfigInput input) {
        if (Objects.isNull(input)) {
            return null;
        }
        return new EmailChannelSettings(input.getHost(), input.getPort(), input.getUsername(),
                input.getPassword(), input.getFrom(), input.getDefaultTo(), input.isStarttls(), input.isSsl());
    }

    @Nullable
    public static DingtalkChannelSettings dingtalkSettings(@Nullable WebhookChannelConfigInput input) {
        if (Objects.isNull(input)) {
            return null;
        }
        return new DingtalkChannelSettings(input.getWebhookUrl(), input.getSecret());
    }

    @Nullable
    public static FeishuChannelSettings feishuSettings(@Nullable WebhookChannelConfigInput input) {
        if (Objects.isNull(input)) {
            return null;
        }
        return new FeishuChannelSettings(input.getWebhookUrl(), input.getSecret());
    }

    @Nullable
    public static TelegramChannelSettings telegramSettings(@Nullable TelegramChannelConfigInput input) {
        if (Objects.isNull(input)) {
            return null;
        }
        return new TelegramChannelSettings(input.getBotToken(), input.getChatId(), input.getApiBaseUrl());
    }

    public static ProfileResponse profile(PlatformProfile profile, List<ChannelConfig> configs) {
        SlowThresholds slow = profile.getSlowThresholds();
        return new ProfileResponse(profile.getTimezone().getId(), profile.isInitialized(),
                new SlowThresholdsRequest(slow.getUrlMs(), slow.getSqlMs(), slow.getCallMs(), slow.getCacheMs()),
                new ChannelsRequest(
                        available(configs, ChannelType.EMAIL),
                        available(configs, ChannelType.DINGTALK),
                        available(configs, ChannelType.FEISHU),
                        available(configs, ChannelType.TELEGRAM)));
    }

    public static ChannelConfigsResponse channelConfigs(List<ChannelConfig> configs, ChannelConfigCodec codec) {
        ChannelConfig emailRow = find(configs, ChannelType.EMAIL);
        ChannelConfig dingtalkRow = find(configs, ChannelType.DINGTALK);
        ChannelConfig feishuRow = find(configs, ChannelType.FEISHU);
        ChannelConfig telegramRow = find(configs, ChannelType.TELEGRAM);

        return new ChannelConfigsResponse(
                toEmailView(emailRow, codec),
                toDingtalkView(dingtalkRow, codec),
                toFeishuView(feishuRow, codec),
                toTelegramView(telegramRow, codec));
    }

    private static EmailChannelConfigView toEmailView(@Nullable ChannelConfig row, ChannelConfigCodec codec) {
        boolean enabled = Objects.nonNull(row) && row.isEnabled();
        String json = Objects.isNull(row) ? null : row.getConfig();
        boolean configured = codec.isConfigured(ChannelType.EMAIL, json);
        EmailChannelSettings settings = codec.decodeEmail(json);
        if (Objects.isNull(settings)) {
            return new EmailChannelConfigView(enabled, configured, "", 465, "", false, "",
                    Lists.newArrayList(), false, true);
        }
        return new EmailChannelConfigView(
                enabled,
                configured,
                Objects.requireNonNullElse(settings.getHost(), ""),
                Objects.requireNonNullElse(settings.getPort(), 465),
                Objects.requireNonNullElse(settings.getUsername(), ""),
                StringUtils.isNotBlank(settings.getPassword()),
                Objects.requireNonNullElse(settings.getFrom(), ""),
                settings.getDefaultTo(),
                settings.isStarttls(),
                settings.isSsl());
    }

    private static WebhookChannelConfigView toDingtalkView(@Nullable ChannelConfig row, ChannelConfigCodec codec) {
        boolean enabled = Objects.nonNull(row) && row.isEnabled();
        String json = Objects.isNull(row) ? null : row.getConfig();
        boolean configured = codec.isConfigured(ChannelType.DINGTALK, json);
        DingtalkChannelSettings settings = codec.decodeDingtalk(json);
        return new WebhookChannelConfigView(
                enabled,
                configured,
                Objects.nonNull(settings) && StringUtils.isNotBlank(settings.getWebhookUrl()),
                Objects.nonNull(settings) && StringUtils.isNotBlank(settings.getSecret()));
    }

    private static WebhookChannelConfigView toFeishuView(@Nullable ChannelConfig row, ChannelConfigCodec codec) {
        boolean enabled = Objects.nonNull(row) && row.isEnabled();
        String json = Objects.isNull(row) ? null : row.getConfig();
        boolean configured = codec.isConfigured(ChannelType.FEISHU, json);
        FeishuChannelSettings settings = codec.decodeFeishu(json);
        return new WebhookChannelConfigView(
                enabled,
                configured,
                Objects.nonNull(settings) && StringUtils.isNotBlank(settings.getWebhookUrl()),
                Objects.nonNull(settings) && StringUtils.isNotBlank(settings.getSecret()));
    }

    private static TelegramChannelConfigView toTelegramView(@Nullable ChannelConfig row, ChannelConfigCodec codec) {
        boolean enabled = Objects.nonNull(row) && row.isEnabled();
        String json = Objects.isNull(row) ? null : row.getConfig();
        boolean configured = codec.isConfigured(ChannelType.TELEGRAM, json);
        TelegramChannelSettings settings = codec.decodeTelegram(json);
        if (Objects.isNull(settings)) {
            return new TelegramChannelConfigView(enabled, configured, false, "", "");
        }
        return new TelegramChannelConfigView(
                enabled,
                configured,
                StringUtils.isNotBlank(settings.getBotToken()),
                Objects.requireNonNullElse(settings.getChatId(), ""),
                Objects.requireNonNullElse(settings.getApiBaseUrl(), ""));
    }

    @Nullable
    private static ChannelConfig find(List<ChannelConfig> configs, ChannelType type) {
        return configs.stream()
                .filter(config -> Objects.equals(config.getType(), type))
                .findFirst()
                .orElse(null);
    }

    private static boolean available(List<ChannelConfig> configs, ChannelType type) {
        return configs.stream().anyMatch(config -> Objects.equals(config.getType(), type) && config.isEnabled());
    }
}
