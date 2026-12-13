package com.neocat.platform.infra.channel;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.collect.Maps;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.application.channel.ChannelConfigCodec;
import com.neocat.platform.application.channel.DingtalkChannelSettings;
import com.neocat.platform.domain.channel.ChannelType;
import java.net.URLEncoder;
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
 * 钉钉自定义机器人 Webhook 发送器。
 */
@Component
public class DingtalkChannelSender implements ChannelSender {

    private final ChannelConfigCodec codec;

    private final HttpNotificationClient httpClient;

    private final ObjectMapper objectMapper;

    public DingtalkChannelSender(ChannelConfigCodec codec, HttpNotificationClient httpClient) {
        this.codec = codec;
        this.httpClient = httpClient;
        this.objectMapper = new ObjectMapper();
    }

    @Override
    public ChannelType type() {
        return ChannelType.DINGTALK;
    }

    @Override
    public ChannelDeliveryResult send(String configJson, String subject, String content,
                                      List<String> recipients, long timeoutMs) {
        DingtalkChannelSettings settings = codec.decodeDingtalk(configJson);
        if (Objects.isNull(settings) || StringUtils.isBlank(settings.getWebhookUrl())) {
            return ChannelDeliveryResult.failure("钉钉通道缺少 Webhook 配置");
        }
        try {
            String targetUrl = settings.getWebhookUrl();
            if (StringUtils.isNotBlank(settings.getSecret())) {
                long timestamp = TimeProvider.millis();
                String signed = sign(timestamp, settings.getSecret());
                String separator = targetUrl.contains("?") ? "&" : "?";
                targetUrl = targetUrl + separator + "timestamp=" + timestamp + "&sign=" + signed;
            }
            Map<String, String> markdown = Maps.newLinkedHashMap();
            markdown.put("title", StringUtils.isBlank(subject) ? "NeoCat 告警通知" : subject);
            markdown.put("text", formatMarkdown(subject, content));

            Map<String, Object> payload = Maps.newLinkedHashMap();
            payload.put("msgtype", "markdown");
            payload.put("markdown", markdown);

            String bodyJson = objectMapper.writeValueAsString(payload);
            HttpNotificationResponse response = httpClient.postJson(targetUrl, bodyJson, timeoutMs);
            return inspectResponse(response);
        } catch (JsonProcessingException e) {
            return ChannelDeliveryResult.failure("钉钉消息序列化失败");
        } catch (GeneralSecurityException e) {
            return ChannelDeliveryResult.failure("钉钉加签失败");
        } catch (RuntimeException e) {
            return ChannelDeliveryResult.failure(e.getMessage());
        }
    }

    static String sign(long timestampMillis, String secret) throws GeneralSecurityException {
        String stringToSign = timestampMillis + "\n" + secret;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] signData = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
        String encoded = Base64.getEncoder().encodeToString(signData);
        return URLEncoder.encode(encoded, StandardCharsets.UTF_8);
    }

    private ChannelDeliveryResult inspectResponse(HttpNotificationResponse response) {
        if (response.getStatusCode() < 200 || response.getStatusCode() >= 300) {
            return ChannelDeliveryResult.failure("钉钉返回 HTTP " + response.getStatusCode());
        }
        if (StringUtils.isBlank(response.getBody())) {
            return ChannelDeliveryResult.success();
        }
        try {
            JsonNode root = objectMapper.readTree(response.getBody());
            int errcode = root.path("errcode").asInt(0);
            if (errcode != 0) {
                String errmsg = root.path("errmsg").asText("未知错误");
                return ChannelDeliveryResult.failure("钉钉返回错误码 " + errcode + "：" + errmsg);
            }
            return ChannelDeliveryResult.success();
        } catch (JsonProcessingException e) {
            return ChannelDeliveryResult.failure("钉钉响应解析失败");
        }
    }

    private String formatMarkdown(String subject, String content) {
        String safeContent = Objects.isNull(content) ? "" : content;
        if (StringUtils.isBlank(subject)) {
            return safeContent;
        }
        if (StringUtils.isBlank(safeContent)) {
            return "### " + subject;
        }
        return "### " + subject + "\n\n" + safeContent;
    }
}
