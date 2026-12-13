package com.neocat.platform.application.channel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.module.paramnames.ParameterNamesModule;
import com.google.common.collect.Lists;
import com.neocat.common.error.ErrorCode;
import com.neocat.common.error.exception.ValidationException;
import com.neocat.platform.domain.channel.ChannelType;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

/**
 * 通道凭据 JSON 编解码、敏感字段留空合并与启用前校验。
 *
 * <p>错误消息与日志严禁输出敏感字段（密码、Webhook URL、Secret、Bot Token）。
 */
@Component
public class ChannelConfigCodec {

    private final ObjectMapper mapper;

    public ChannelConfigCodec() {
        this.mapper = new ObjectMapper()
                .registerModule(new ParameterNamesModule())
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    @Nullable
    public EmailChannelSettings decodeEmail(@Nullable String configJson) {
        return decode(configJson, EmailChannelSettings.class);
    }

    @Nullable
    public DingtalkChannelSettings decodeDingtalk(@Nullable String configJson) {
        return decode(configJson, DingtalkChannelSettings.class);
    }

    @Nullable
    public FeishuChannelSettings decodeFeishu(@Nullable String configJson) {
        return decode(configJson, FeishuChannelSettings.class);
    }

    @Nullable
    public TelegramChannelSettings decodeTelegram(@Nullable String configJson) {
        return decode(configJson, TelegramChannelSettings.class);
    }

    public String encode(Object settings) {
        try {
            return mapper.writeValueAsString(settings);
        } catch (JsonProcessingException e) {
            throw new ValidationException(ErrorCode.INVALID_PARAM, "通道配置序列化失败");
        }
    }

    @Nullable
    public String mergeEmail(@Nullable String existingJson, @Nullable EmailChannelSettings incoming) {
        EmailChannelSettings existing = decodeEmail(existingJson);
        if (Objects.isNull(incoming)) {
            return existingJson;
        }
        String password = keepSecretIfBlank(incoming.getPassword(),
                Objects.isNull(existing) ? null : existing.getPassword());
        List<String> normalizedTo = normalizeRecipients(incoming.getDefaultTo());
        EmailChannelSettings merged = new EmailChannelSettings(
                trimToNull(incoming.getHost()),
                incoming.getPort(),
                trimToNull(incoming.getUsername()),
                password,
                trimToNull(incoming.getFrom()),
                normalizedTo,
                incoming.isStarttls(),
                incoming.isSsl());
        if (isEmailAllEmpty(merged)) {
            return null;
        }
        return encode(merged);
    }

    @Nullable
    public String mergeDingtalk(@Nullable String existingJson, @Nullable DingtalkChannelSettings incoming) {
        DingtalkChannelSettings existing = decodeDingtalk(existingJson);
        if (Objects.isNull(incoming)) {
            return existingJson;
        }
        String webhook = keepSecretIfBlank(incoming.getWebhookUrl(),
                Objects.isNull(existing) ? null : existing.getWebhookUrl());
        String secret = keepSecretIfBlank(incoming.getSecret(),
                Objects.isNull(existing) ? null : existing.getSecret());
        if (StringUtils.isBlank(webhook) && StringUtils.isBlank(secret)) {
            return null;
        }
        return encode(new DingtalkChannelSettings(webhook, secret));
    }

    @Nullable
    public String mergeFeishu(@Nullable String existingJson, @Nullable FeishuChannelSettings incoming) {
        FeishuChannelSettings existing = decodeFeishu(existingJson);
        if (Objects.isNull(incoming)) {
            return existingJson;
        }
        String webhook = keepSecretIfBlank(incoming.getWebhookUrl(),
                Objects.isNull(existing) ? null : existing.getWebhookUrl());
        String secret = keepSecretIfBlank(incoming.getSecret(),
                Objects.isNull(existing) ? null : existing.getSecret());
        if (StringUtils.isBlank(webhook) && StringUtils.isBlank(secret)) {
            return null;
        }
        return encode(new FeishuChannelSettings(webhook, secret));
    }

    @Nullable
    public String mergeTelegram(@Nullable String existingJson, @Nullable TelegramChannelSettings incoming) {
        TelegramChannelSettings existing = decodeTelegram(existingJson);
        if (Objects.isNull(incoming)) {
            return existingJson;
        }
        String botToken = keepSecretIfBlank(incoming.getBotToken(),
                Objects.isNull(existing) ? null : existing.getBotToken());
        String chatId = trimToNull(incoming.getChatId());
        String apiBaseUrl = normalizeApiBaseUrl(incoming.getApiBaseUrl());
        if (StringUtils.isBlank(botToken) && StringUtils.isBlank(chatId) && StringUtils.isBlank(apiBaseUrl)) {
            return null;
        }
        return encode(new TelegramChannelSettings(botToken, chatId, apiBaseUrl));
    }

    public boolean isConfigured(ChannelType type, @Nullable String configJson) {
        if (StringUtils.isBlank(configJson)) {
            return false;
        }
        if (Objects.equals(type, ChannelType.EMAIL)) {
            EmailChannelSettings settings = decodeEmail(configJson);
            return Objects.nonNull(settings)
                    && StringUtils.isNotBlank(settings.getHost())
                    && validPort(settings.getPort())
                    && StringUtils.isNotBlank(settings.getFrom());
        }
        if (Objects.equals(type, ChannelType.DINGTALK)) {
            DingtalkChannelSettings settings = decodeDingtalk(configJson);
            return Objects.nonNull(settings) && validHttpUrl(settings.getWebhookUrl());
        }
        if (Objects.equals(type, ChannelType.FEISHU)) {
            FeishuChannelSettings settings = decodeFeishu(configJson);
            return Objects.nonNull(settings) && validHttpUrl(settings.getWebhookUrl());
        }
        if (Objects.equals(type, ChannelType.TELEGRAM)) {
            TelegramChannelSettings settings = decodeTelegram(configJson);
            return Objects.nonNull(settings)
                    && StringUtils.isNotBlank(settings.getBotToken())
                    && StringUtils.isNotBlank(settings.getChatId())
                    && (StringUtils.isBlank(settings.getApiBaseUrl()) || validHttpUrl(settings.getApiBaseUrl()));
        }
        return false;
    }

    public void validateReadyForUse(ChannelType type, @Nullable String configJson) {
        if (Objects.equals(type, ChannelType.EMAIL)) {
            EmailChannelSettings settings = decodeEmail(configJson);
            if (Objects.isNull(settings) || StringUtils.isBlank(settings.getHost())) {
                throw new ValidationException(ErrorCode.INVALID_PARAM, "邮件通道启用前必须填写 SMTP 服务器地址");
            }
            if (!validPort(settings.getPort())) {
                throw new ValidationException(ErrorCode.INVALID_PARAM, "邮件通道 SMTP 端口必须在 1-65535 之间");
            }
            if (StringUtils.isBlank(settings.getFrom()) || !settings.getFrom().contains("@")) {
                throw new ValidationException(ErrorCode.INVALID_PARAM, "邮件通道启用前必须填写合法的发件邮箱");
            }
            return;
        }
        if (Objects.equals(type, ChannelType.DINGTALK)) {
            DingtalkChannelSettings settings = decodeDingtalk(configJson);
            if (Objects.isNull(settings) || !validHttpUrl(settings.getWebhookUrl())) {
                throw new ValidationException(ErrorCode.INVALID_PARAM, "钉钉通道启用前必须填写合法的 Webhook 地址");
            }
            return;
        }
        if (Objects.equals(type, ChannelType.FEISHU)) {
            FeishuChannelSettings settings = decodeFeishu(configJson);
            if (Objects.isNull(settings) || !validHttpUrl(settings.getWebhookUrl())) {
                throw new ValidationException(ErrorCode.INVALID_PARAM, "飞书通道启用前必须填写合法的 Webhook 地址");
            }
            return;
        }
        if (Objects.equals(type, ChannelType.TELEGRAM)) {
            TelegramChannelSettings settings = decodeTelegram(configJson);
            if (Objects.isNull(settings) || StringUtils.isBlank(settings.getBotToken())) {
                throw new ValidationException(ErrorCode.INVALID_PARAM, "Telegram 通道启用前必须填写 Bot Token");
            }
            if (StringUtils.isBlank(settings.getChatId())) {
                throw new ValidationException(ErrorCode.INVALID_PARAM, "Telegram 通道启用前必须填写 Chat ID");
            }
            if (StringUtils.isNotBlank(settings.getApiBaseUrl()) && !validHttpUrl(settings.getApiBaseUrl())) {
                throw new ValidationException(ErrorCode.INVALID_PARAM, "Telegram API 地址必须以 http:// 或 https:// 开头");
            }
        }
    }

    @Nullable
    private <T> T decode(@Nullable String configJson, Class<T> type) {
        if (StringUtils.isBlank(configJson)) {
            return null;
        }
        try {
            return mapper.readValue(configJson, type);
        } catch (JsonProcessingException e) {
            return null;
        }
    }

    private boolean isEmailAllEmpty(EmailChannelSettings settings) {
        return StringUtils.isBlank(settings.getHost())
                && Objects.isNull(settings.getPort())
                && StringUtils.isBlank(settings.getUsername())
                && StringUtils.isBlank(settings.getPassword())
                && StringUtils.isBlank(settings.getFrom())
                && CollectionUtils.isEmpty(settings.getDefaultTo());
    }

    private List<String> normalizeRecipients(@Nullable List<String> raw) {
        if (CollectionUtils.isEmpty(raw)) {
            return Lists.newArrayList();
        }
        Set<String> unique = new LinkedHashSet<>();
        for (String item : raw) {
            String trimmed = trimToNull(item);
            if (Objects.nonNull(trimmed)) {
                unique.add(trimmed);
            }
        }
        return Lists.newArrayList(unique);
    }

    @Nullable
    private String keepSecretIfBlank(@Nullable String incoming, @Nullable String existing) {
        String trimmed = trimToNull(incoming);
        return Objects.nonNull(trimmed) ? trimmed : trimToNull(existing);
    }

    @Nullable
    private String normalizeApiBaseUrl(@Nullable String apiBaseUrl) {
        String trimmed = trimToNull(apiBaseUrl);
        if (Objects.isNull(trimmed)) {
            return null;
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return StringUtils.isBlank(trimmed) ? null : trimmed;
    }

    private boolean validPort(@Nullable Integer port) {
        return Objects.nonNull(port) && port >= 1 && port <= 65535;
    }

    private boolean validHttpUrl(@Nullable String url) {
        if (StringUtils.isBlank(url)) {
            return false;
        }
        String lower = url.toLowerCase();
        return lower.startsWith("https://") || lower.startsWith("http://");
    }

    @Nullable
    private String trimToNull(@Nullable String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        return value.trim();
    }
}
