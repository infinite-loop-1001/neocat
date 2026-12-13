package com.neocat.platform.infra.channel;

import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/**
 * SMTP 邮件实际传输钩子；生产直接委派 {@link JavaMailSenderImpl#send(SimpleMailMessage)}，单测可替换。
 */
@FunctionalInterface
public interface SmtpMailTransport {

    void send(JavaMailSenderImpl sender, SimpleMailMessage message);
}
