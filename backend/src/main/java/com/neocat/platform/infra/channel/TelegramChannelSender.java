package com.neocat.platform.infra.channel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.Maps;
import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.application.channel.ChannelConfigCodec;
import com.neocat.platform.application.channel.TelegramChannelSettings;
import com.neocat.platform.domain.channel.ChannelType;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * Telegram Bot API {@code sendMessage} 发送器。
 */
@Component
public class TelegramChannelSender implements ChannelSender {

    private final ChannelConfigCodec codec;

    private final HttpNotificationClient httpClient;

    private final ObjectMapper objectMapper;

    public TelegramChannelSender(ChannelConfigCodec codec, HttpNotificationClient httpClient) {
        this.codec = codec;
        this.httpClient = httpClient;
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public ChannelType type() {
        return ChannelType.TELEGRAM;
    }

    @Override
    public ChannelDeliveryResult send(String configJson, String subject, String content,
                                      List<String> recipients, long timeoutMs) {
        TelegramChannelSettings settings = codec.decodeTelegram(configJson);
        if (Objects.isNull(settings) || StringUtils.isBlank(settings.getBotToken())
                || StringUtils.isBlank(settings.getChatId())) {
            return ChannelDeliveryResult.failure("Telegram 通道缺少 Bot Token 或 Chat ID 配置");
        }
        try {
            String baseUrl = StringUtils.isBlank(settings.getApiBaseUrl())
                    ? TelegramChannelSettings.DEFAULT_API_BASE_URL
                    : settings.getApiBaseUrl();
            String endpoint = baseUrl + "/bot" + settings.getBotToken() + "/sendMessage";

            Map<String, Object> payload = Maps.newLinkedHashMap();
            payload.put("chat_id", settings.getChatId());
            payload.put("text", formatText(subject, content));
            payload.put("disable_web_page_preview", true);

            String bodyJson = objectMapper.writeValueAsString(payload);
            HttpNotificationResponse response = httpClient.postJson(endpoint, bodyJson, timeoutMs);
            return inspectResponse(response);
        } catch (JsonProcessingException e) {
            return ChannelDeliveryResult.failure("Telegram 消息序列化失败");
        } catch (RuntimeException e) {
            return ChannelDeliveryResult.failure(e.getMessage());
        }
    }

    private ChannelDeliveryResult inspectResponse(HttpNotificationResponse response) {
        if (response.getStatusCode() < 200 || response.getStatusCode() >= 300) {
            String description = extractDescription(response.getBody());
            String detail = StringUtils.isBlank(description) ? "" : "：" + description;
            return ChannelDeliveryResult.failure("Telegram 返回 HTTP " + response.getStatusCode() + detail);
        }
        if (StringUtils.isBlank(response.getBody())) {
            return ChannelDeliveryResult.success();
        }
        try {
            JsonNode root = objectMapper.readTree(response.getBody());
            if (!root.path("ok").asBoolean(false)) {
                int errorCode = root.path("error_code").asInt(-1);
                String description = root.path("description").asText("未知错误");
                return ChannelDeliveryResult.failure("Telegram 返回错误 " + errorCode + "：" + description);
            }
            return ChannelDeliveryResult.success();
        } catch (JsonProcessingException e) {
            return ChannelDeliveryResult.failure("Telegram 响应解析失败");
        }
    }

    private String extractDescription(String body) {
        if (StringUtils.isBlank(body)) {
            return "";
        }
        try {
            return objectMapper.readTree(body).path("description").asText("");
        } catch (JsonProcessingException e) {
            return "";
        }
    }

    private String formatText(String subject, String content) {
        if (StringUtils.isBlank(subject)) {
            return Objects.isNull(content) ? "" : content;
        }
        if (StringUtils.isBlank(content)) {
            return subject;
        }
        return subject + "\n\n" + content;
    }
}
