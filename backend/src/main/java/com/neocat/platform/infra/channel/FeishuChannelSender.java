package com.neocat.platform.infra.channel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.Maps;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.application.channel.ChannelConfigCodec;
import com.neocat.platform.application.channel.FeishuChannelSettings;
import com.neocat.platform.domain.channel.ChannelType;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

/**
 * 飞书自定义机器人 Webhook 发送器。
 */
@Component
public class FeishuChannelSender implements ChannelSender {

    private final ChannelConfigCodec codec;

    private final HttpNotificationClient httpClient;

    private final ObjectMapper objectMapper;

    public FeishuChannelSender(ChannelConfigCodec codec, HttpNotificationClient httpClient) {
        this.codec = codec;
        this.httpClient = httpClient;
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public ChannelType type() {
        return ChannelType.FEISHU;
    }

    @Override
    public ChannelDeliveryResult send(String configJson, String subject, String content,
                                      List<String> recipients, long timeoutMs) {
        FeishuChannelSettings settings = codec.decodeFeishu(configJson);
        if (Objects.isNull(settings) || StringUtils.isBlank(settings.getWebhookUrl())) {
            return ChannelDeliveryResult.failure("飞书通道缺少 Webhook 配置");
        }
        try {
            Map<String, Object> payload = Maps.newLinkedHashMap();
            if (StringUtils.isNotBlank(settings.getSecret())) {
                String timestamp = String.valueOf(TimeProvider.now().getEpochSecond());
                payload.put("timestamp", timestamp);
                payload.put("sign", sign(timestamp, settings.getSecret()));
            }
            Map<String, String> textContent = Maps.newLinkedHashMap();
            textContent.put("text", formatBody(subject, content));
            payload.put("msg_type", "text");
            payload.put("content", textContent);

            String bodyJson = objectMapper.writeValueAsString(payload);
            HttpNotificationResponse response = httpClient.postJson(settings.getWebhookUrl(), bodyJson, timeoutMs);
            return inspectResponse(response);
        } catch (JsonProcessingException e) {
            return ChannelDeliveryResult.failure("飞书消息序列化失败");
        } catch (GeneralSecurityException e) {
            return ChannelDeliveryResult.failure("飞书加签失败");
        } catch (RuntimeException e) {
            return ChannelDeliveryResult.failure(e.getMessage());
        }
    }

    static String sign(String timestampSeconds, String secret) throws GeneralSecurityException {
        String stringToSign = timestampSeconds + "\n" + secret;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(stringToSign.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] signData = mac.doFinal(new byte[0]);
        return Base64.getEncoder().encodeToString(signData);
    }

    private ChannelDeliveryResult inspectResponse(HttpNotificationResponse response) {
        if (response.getStatusCode() < 200 || response.getStatusCode() >= 300) {
            return ChannelDeliveryResult.failure("飞书返回 HTTP " + response.getStatusCode());
        }
        if (StringUtils.isBlank(response.getBody())) {
            return ChannelDeliveryResult.success();
        }
        try {
            JsonNode root = objectMapper.readTree(response.getBody());
            if (root.has("code")) {
                int code = root.get("code").asInt(-1);
                if (code != 0) {
                    String msg = root.path("msg").asText("未知错误");
                    return ChannelDeliveryResult.failure("飞书返回错误码 " + code + "：" + msg);
                }
            } else if (root.has("StatusCode")) {
                int statusCode = root.get("StatusCode").asInt(-1);
                if (statusCode != 0) {
                    String msg = root.path("StatusMessage").asText("未知错误");
                    return ChannelDeliveryResult.failure("飞书返回状态码 " + statusCode + "：" + msg);
                }
            }
            return ChannelDeliveryResult.success();
        } catch (JsonProcessingException e) {
            return ChannelDeliveryResult.failure("飞书响应解析失败");
        }
    }

    private String formatBody(String subject, String content) {
        if (StringUtils.isBlank(subject)) {
            return Objects.isNull(content) ? "" : content;
        }
        if (StringUtils.isBlank(content)) {
            return subject;
        }
        return subject + "\n" + content;
    }
}
