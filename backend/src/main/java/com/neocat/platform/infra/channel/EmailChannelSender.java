package com.neocat.platform.infra.channel;

import com.google.common.collect.Lists;
import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.application.channel.ChannelConfigCodec;
import com.neocat.platform.application.channel.EmailChannelSettings;
import com.neocat.platform.domain.channel.ChannelType;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

/**
 * 邮件通道 SMTP 发送器。
 *
 * <p>采用平台级配置：合并规则中具备邮箱格式的接收人与平台默认收件箱（去重）。
 */
@Component
public class EmailChannelSender implements ChannelSender {

    private final ChannelConfigCodec codec;

    private final SmtpMailTransport transport;

    @Autowired
    public EmailChannelSender(ChannelConfigCodec codec) {
        this(codec, JavaMailSenderImpl::send);
    }

    EmailChannelSender(ChannelConfigCodec codec, SmtpMailTransport transport) {
        this.codec = codec;
        this.transport = transport;
    }

    @Override
    public ChannelType type() {
        return ChannelType.EMAIL;
    }

    @Override
    public ChannelDeliveryResult send(String configJson, String subject, String content,
                                      List<String> recipients, long timeoutMs) {
        EmailChannelSettings settings = codec.decodeEmail(configJson);
        if (Objects.isNull(settings) || StringUtils.isBlank(settings.getHost())
                || Objects.isNull(settings.getPort()) || StringUtils.isBlank(settings.getFrom())) {
            return ChannelDeliveryResult.failure("邮件通道缺少 SMTP 主机、端口或发件人配置");
        }
        List<String> addresses = resolveRecipients(settings.getDefaultTo(), recipients);
        if (CollectionUtils.isEmpty(addresses)) {
            return ChannelDeliveryResult.failure("邮件通道未配置默认收件箱且规则接收人不含邮箱地址");
        }
        try {
            JavaMailSenderImpl mailSender = buildSender(settings, timeoutMs);
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(settings.getFrom());
            message.setTo(addresses.toArray(new String[0]));
            message.setSubject(StringUtils.isBlank(subject) ? "NeoCat 告警通知" : subject);
            message.setText(Objects.isNull(content) ? "" : content);
            transport.send(mailSender, message);
            return ChannelDeliveryResult.success();
        } catch (MailException e) {
            return ChannelDeliveryResult.failure("SMTP 发送失败：" + e.getClass().getSimpleName());
        } catch (RuntimeException e) {
            return ChannelDeliveryResult.failure("邮件发送失败：" + e.getClass().getSimpleName());
        }
    }

    static List<String> resolveRecipients(List<String> defaultTo, List<String> ruleRecipients) {
        Set<String> resolved = new LinkedHashSet<>();
        if (CollectionUtils.isNotEmpty(ruleRecipients)) {
            for (String recipient : ruleRecipients) {
                if (isEmailAddress(recipient)) {
                    resolved.add(recipient.trim());
                }
            }
        }
        if (CollectionUtils.isNotEmpty(defaultTo)) {
            for (String address : defaultTo) {
                if (isEmailAddress(address)) {
                    resolved.add(address.trim());
                }
            }
        }
        return Lists.newArrayList(resolved);
    }

    private JavaMailSenderImpl buildSender(EmailChannelSettings settings, long timeoutMs) {
        long effectiveTimeout = timeoutMs > 0 ? timeoutMs : 5000L;
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(settings.getHost());
        sender.setPort(settings.getPort());
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        if (StringUtils.isNotBlank(settings.getUsername())) {
            sender.setUsername(settings.getUsername());
        }
        if (StringUtils.isNotBlank(settings.getPassword())) {
            sender.setPassword(settings.getPassword());
        }
        Properties props = sender.getJavaMailProperties();
        boolean auth = StringUtils.isNotBlank(settings.getUsername())
                || StringUtils.isNotBlank(settings.getPassword());
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", String.valueOf(auth));
        props.put("mail.smtp.starttls.enable", String.valueOf(settings.isStarttls()));
        props.put("mail.smtp.ssl.enable", String.valueOf(settings.isSsl()));
        props.put("mail.smtp.connectiontimeout", String.valueOf(effectiveTimeout));
        props.put("mail.smtp.timeout", String.valueOf(effectiveTimeout));
        props.put("mail.smtp.writetimeout", String.valueOf(effectiveTimeout));
        return sender;
    }

    private static boolean isEmailAddress(String value) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        String trimmed = value.trim();
        int at = trimmed.indexOf('@');
        return at > 0 && at < trimmed.length() - 1;
    }
}
