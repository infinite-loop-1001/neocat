package com.neocat.platform.infra.channel

import com.fasterxml.jackson.databind.ObjectMapper
import com.neocat.common.time.clock.TimeProvider
import com.neocat.platform.application.channel.ChannelConfigCodec
import com.neocat.platform.application.channel.DingtalkChannelSettings
import com.neocat.platform.application.channel.EmailChannelSettings
import com.neocat.platform.application.channel.FeishuChannelSettings
import com.neocat.platform.application.channel.TelegramChannelSettings
import com.neocat.platform.domain.channel.ChannelConfig
import com.neocat.platform.domain.channel.ChannelConfigRepository
import com.neocat.platform.domain.channel.ChannelType
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSenderImpl
import spock.lang.Specification

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class ChannelSendersSpec extends Specification {

    def cleanup() {
        TimeProvider.clock = Clock.systemUTC()
    }

    ChannelConfigCodec codec = new ChannelConfigCodec()
    ObjectMapper json = new ObjectMapper()

    def "飞书发送器携带签名时按官方 HMAC-SHA256 算法生成 timestamp 与 sign，并校验 code==0"() {
        given:
        TimeProvider.clock = Clock.fixed(Instant.ofEpochSecond(1_700_000_000L), ZoneOffset.UTC)
        def captured = [:]
        HttpNotificationClient client = { String url, String body, long timeout ->
            captured.url = url
            captured.body = body
            captured.timeout = timeout
            return new HttpNotificationResponse(200, '{"code":0,"msg":"success"}')
        }
        def sender = new FeishuChannelSender(codec, client)
        def cfg = codec.encode(new FeishuChannelSettings('https://open.feishu.cn/open-apis/bot/v2/hook/k1', 'my-secret'))

        when:
        def result = sender.send(cfg, '告警标题', '正文内容', ['alice'], 3000L)
        def payload = json.readTree(captured.body as String)

        then:
        result.isDelivered()
        captured.url == 'https://open.feishu.cn/open-apis/bot/v2/hook/k1'
        captured.timeout == 3000L
        payload.get('msg_type').asText() == 'text'
        payload.get('content').get('text').asText() == '告警标题\n正文内容'
        payload.get('timestamp').asText() == '1700000000'
        payload.get('sign').asText() == FeishuChannelSender.sign('1700000000', 'my-secret')
    }

    def "飞书返回非零业务码时判定发送失败且不泄漏密钥"() {
        given:
        HttpNotificationClient client = { String url, String body, long timeout ->
            return new HttpNotificationResponse(200, '{"code":19021,"msg":"sign match fail"}')
        }
        def sender = new FeishuChannelSender(codec, client)
        def cfg = codec.encode(new FeishuChannelSettings('https://open.feishu.cn/open-apis/bot/v2/hook/SECRET_HOOK', 'SECRET_KEY'))

        when:
        def result = sender.send(cfg, '标题', '正文', ['alice'], 2000L)

        then:
        !result.isDelivered()
        result.getErrorSummary().contains('19021')
        !result.getErrorSummary().contains('SECRET_HOOK')
        !result.getErrorSummary().contains('SECRET_KEY')
    }

    def "钉钉发送器携带加签密钥时追加 timestamp 与 URLEncode sign，并校验 errcode==0"() {
        given:
        TimeProvider.clock = Clock.fixed(Instant.ofEpochMilli(1_700_000_000_123L), ZoneOffset.UTC)
        def captured = [:]
        HttpNotificationClient client = { String url, String body, long timeout ->
            captured.url = url
            captured.body = body
            return new HttpNotificationResponse(200, '{"errcode":0,"errmsg":"ok"}')
        }
        def sender = new DingtalkChannelSender(codec, client)
        def cfg = codec.encode(new DingtalkChannelSettings(
                'https://oapi.dingtalk.com/robot/send?access_token=abc', 'SEC123'))

        when:
        def result = sender.send(cfg, '订单告警', '失败率超过 5%', ['alice'], 4000L)
        def payload = json.readTree(captured.body as String)
        def expectedSign = DingtalkChannelSender.sign(1_700_000_000_123L, 'SEC123')

        then:
        result.isDelivered()
        captured.url == "https://oapi.dingtalk.com/robot/send?access_token=abc&timestamp=1700000000123&sign=${expectedSign}"
        payload.get('msgtype').asText() == 'markdown'
        payload.get('markdown').get('title').asText() == '订单告警'
        payload.get('markdown').get('text').asText().contains('失败率超过 5%')
    }

    def "钉钉返回非零 errcode 时判定失败"() {
        given:
        HttpNotificationClient client = { String url, String body, long timeout ->
            return new HttpNotificationResponse(200, '{"errcode":310000,"errmsg":"keywords not in content"}')
        }
        def sender = new DingtalkChannelSender(codec, client)
        def cfg = codec.encode(new DingtalkChannelSettings('https://oapi.dingtalk.com/robot/send?access_token=abc', null))

        when:
        def result = sender.send(cfg, '标题', '内容', ['alice'], 2000L)

        then:
        !result.isDelivered()
        result.getErrorSummary().contains('310000')
    }

    def "Telegram 发送器按 Bot API 构造 sendMessage 请求，失败时不泄漏 Bot Token"() {
        given:
        def captured = [:]
        HttpNotificationClient okClient = { String url, String body, long timeout ->
            captured.url = url
            captured.body = body
            return new HttpNotificationResponse(200, '{"ok":true,"result":{"message_id":42}}')
        }
        def okSender = new TelegramChannelSender(codec, okClient)
        def cfg = codec.encode(new TelegramChannelSettings('999:SUPER_BOT_TOKEN', '-100555', ''))

        when:
        def okResult = okSender.send(cfg, '标题', '正文', ['alice'], 3000L)
        def payload = json.readTree(captured.body as String)

        then:
        okResult.isDelivered()
        captured.url == 'https://api.telegram.org/bot999:SUPER_BOT_TOKEN/sendMessage'
        payload.get('chat_id').asText() == '-100555'
        payload.get('text').asText() == '标题\n\n正文'
        payload.get('disable_web_page_preview').asBoolean()

        when: "Telegram 返回错误响应"
        HttpNotificationClient failClient = { String url, String body, long timeout ->
            return new HttpNotificationResponse(400, '{"ok":false,"error_code":400,"description":"Bad Request: chat not found"}')
        }
        def failResult = new TelegramChannelSender(codec, failClient).send(cfg, '标题', '正文', ['alice'], 3000L)

        then:
        !failResult.isDelivered()
        failResult.getErrorSummary().contains('chat not found')
        !failResult.getErrorSummary().contains('SUPER_BOT_TOKEN')
    }

    def "邮件发送器正确装配 SMTP 参数并合并规则邮箱与平台默认收件箱"() {
        given:
        JavaMailSenderImpl capturedSender = null
        SimpleMailMessage capturedMessage = null
        SmtpMailTransport transport = { JavaMailSenderImpl s, SimpleMailMessage m ->
            capturedSender = s
            capturedMessage = m
        }
        def sender = new EmailChannelSender(codec, transport)
        def cfg = codec.encode(new EmailChannelSettings(
                'smtp.example.com', 465, 'neocat@example.com', 'smtp-pass',
                'neocat@example.com', ['ops@example.com', 'oncall@example.com'], false, true))

        when:
        def result = sender.send(cfg, '[NeoCat] 告警', '内容体', ['keith.ji', 'dev@example.com', 'ops@example.com'], 6000L)

        then:
        result.isDelivered()
        capturedSender.getHost() == 'smtp.example.com'
        capturedSender.getPort() == 465
        capturedSender.getUsername() == 'neocat@example.com'
        capturedSender.getPassword() == 'smtp-pass'
        capturedSender.getJavaMailProperties().getProperty('mail.smtp.ssl.enable') == 'true'
        capturedSender.getJavaMailProperties().getProperty('mail.smtp.starttls.enable') == 'false'
        capturedSender.getJavaMailProperties().getProperty('mail.smtp.timeout') == '6000'
        capturedMessage.getFrom() == 'neocat@example.com'
        capturedMessage.getTo() as List == ['dev@example.com', 'ops@example.com', 'oncall@example.com']
        capturedMessage.getSubject() == '[NeoCat] 告警'
        capturedMessage.getText() == '内容体'
    }

    def "邮件通道无默认收件箱且规则接收人不含邮箱时安全失败"() {
        given:
        def sender = new EmailChannelSender(codec, { s, m -> throw new AssertionError('should not send') })
        def cfg = codec.encode(new EmailChannelSettings(
                'smtp.example.com', 25, '', '', 'neocat@example.com', [], false, false))

        when:
        def result = sender.send(cfg, '标题', '正文', ['keith.ji'], 3000L)

        then:
        !result.isDelivered()
        result.getErrorSummary().contains('默认收件箱')
    }

    def "统一分发器对未启用通道拒绝正式投递，但允许管理员对已保存配置执行测试发送"() {
        given:
        def tgCfg = codec.encode(new TelegramChannelSettings('1:tok', '-1001', 'https://tg.local'))
        def repo = Stub(ChannelConfigRepository) {
            findAll() >> [new ChannelConfig(ChannelType.TELEGRAM, false, tgCfg)]
        }
        HttpNotificationClient client = { String url, String body, long timeout ->
            return new HttpNotificationResponse(200, '{"ok":true}')
        }
        def dispatcher = new PlatformNotificationDispatcher(repo, [new TelegramChannelSender(codec, client)])

        when:
        def prod = dispatcher.send('TELEGRAM', 's', 'c', ['alice'], 3000L)
        def test = dispatcher.testChannel(ChannelType.TELEGRAM, 's', 'c', ['root'], 3000L)

        then:
        !prod.isDelivered()
        test.isDelivered()
    }
}
