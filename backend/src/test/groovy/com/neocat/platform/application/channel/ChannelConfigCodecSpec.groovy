package com.neocat.platform.application.channel

import com.fasterxml.jackson.databind.ObjectMapper
import com.neocat.common.error.ErrorCode
import com.neocat.common.error.exception.AuthorizationException
import com.neocat.common.error.exception.ValidationException
import com.neocat.common.http.context.RequestActor
import com.neocat.common.time.clock.TimeProvider
import com.neocat.platform.api.http.PlatformController
import com.neocat.platform.api.http.convert.PlatformConvert
import com.neocat.platform.api.http.dto.channel.EmailChannelConfigInput
import com.neocat.platform.api.http.dto.channel.TelegramChannelConfigInput
import com.neocat.platform.api.http.dto.channel.WebhookChannelConfigInput
import com.neocat.platform.api.http.dto.profile.ChannelsRequest
import com.neocat.platform.api.internal.ChannelDeliveryResult
import com.neocat.platform.domain.channel.ChannelConfig
import com.neocat.platform.domain.channel.ChannelConfigRepository
import com.neocat.platform.domain.channel.ChannelType
import com.neocat.platform.domain.profile.PlatformProfile
import com.neocat.platform.domain.profile.PlatformService
import org.springframework.mock.web.MockHttpServletRequest
import spock.lang.Specification

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class ChannelConfigCodecSpec extends Specification {

    def cleanup() {
        TimeProvider.clock = Clock.systemUTC()
    }

    ChannelConfigCodec codec = new ChannelConfigCodec()

    def "敏感字段留空时保留数据库已有凭据，填写新值时覆盖"() {
        given:
        def initialEmail = codec.encode(new EmailChannelSettings(
                'smtp.example.com', 465, 'user@example.com', 'old-secret-pass',
                'noreply@example.com', ['ops@example.com'], false, true))
        def initialFeishu = codec.encode(new FeishuChannelSettings(
                'https://open.feishu.cn/open-apis/bot/v2/hook/old-hook', 'old-feishu-secret'))
        def initialTg = codec.encode(new TelegramChannelSettings(
                '11111:OLD_TOKEN', '-100123', 'https://proxy.example.com'))

        when:
        def mergedEmail = codec.decodeEmail(codec.mergeEmail(initialEmail, new EmailChannelSettings(
                'smtp.example.com', 587, 'user@example.com', '', 'noreply@example.com',
                ['ops@example.com', 'oncall@example.com'], true, false)))
        def mergedFeishu = codec.decodeFeishu(codec.mergeFeishu(initialFeishu, new FeishuChannelSettings(
                null, 'new-feishu-secret')))
        def mergedTg = codec.decodeTelegram(codec.mergeTelegram(initialTg, new TelegramChannelSettings(
                '   ', '-100999', 'https://proxy.example.com/')))

        then:
        mergedEmail.getPassword() == 'old-secret-pass'
        mergedEmail.getPort() == 587
        mergedEmail.getDefaultTo() == ['ops@example.com', 'oncall@example.com']
        mergedEmail.isStarttls()
        !mergedEmail.isSsl()

        mergedFeishu.getWebhookUrl() == 'https://open.feishu.cn/open-apis/bot/v2/hook/old-hook'
        mergedFeishu.getSecret() == 'new-feishu-secret'

        mergedTg.getBotToken() == '11111:OLD_TOKEN'
        mergedTg.getChatId() == '-100999'
        mergedTg.getApiBaseUrl() == 'https://proxy.example.com'
    }

    def "开启通道但缺少必填凭据时拒绝保存"() {
        when:
        codec.validateReadyForUse(type, configJson)

        then:
        def e = thrown(ValidationException)
        e.code() == ErrorCode.INVALID_PARAM

        where:
        type                 | configJson
        ChannelType.EMAIL    | '{"host":"smtp.example.com","port":465,"from":"invalid"}'
        ChannelType.DINGTALK | '{"webhookUrl":"ftp://invalid"}'
        ChannelType.FEISHU   | null
        ChannelType.TELEGRAM | '{"botToken":"123:abc","chatId":""}'
    }

    def "脱敏视图不返回任何明文密钥、密码、Webhook 或 BotToken"() {
        given:
        def configs = [
                new ChannelConfig(ChannelType.EMAIL, true, codec.encode(new EmailChannelSettings(
                        'smtp.example.com', 465, 'neo@example.com', 'SMTP_SUPER_SECRET',
                        'neo@example.com', ['ops@example.com'], false, true))),
                new ChannelConfig(ChannelType.DINGTALK, true, codec.encode(new DingtalkChannelSettings(
                        'https://oapi.dingtalk.com/robot/send?access_token=DING_SECRET_TOKEN', 'DING_SIGN_SECRET'))),
                new ChannelConfig(ChannelType.FEISHU, true, codec.encode(new FeishuChannelSettings(
                        'https://open.feishu.cn/open-apis/bot/v2/hook/FEISHU_SECRET_HOOK', 'FEISHU_SIGN_SECRET'))),
                new ChannelConfig(ChannelType.TELEGRAM, true, codec.encode(new TelegramChannelSettings(
                        '99999:TG_SECRET_TOKEN', '-100777', '')))
        ]

        when:
        def view = PlatformConvert.channelConfigs(configs, codec)
        def serialized = new ObjectMapper().writeValueAsString(view)

        then:
        view.getEmail().isHasPassword()
        view.getEmail().isConfigured()
        view.getDingtalk().isHasWebhookUrl()
        view.getDingtalk().isHasSecret()
        view.getFeishu().isHasWebhookUrl()
        view.getFeishu().isHasSecret()
        view.getTelegram().isHasBotToken()
        view.getTelegram().getChatId() == '-100777'

        !serialized.contains('SMTP_SUPER_SECRET')
        !serialized.contains('DING_SECRET_TOKEN')
        !serialized.contains('DING_SIGN_SECRET')
        !serialized.contains('FEISHU_SECRET_HOOK')
        !serialized.contains('FEISHU_SIGN_SECRET')
        !serialized.contains('TG_SECRET_TOKEN')
    }

    def "管理端接口校验管理员权限，管理员可保存并触发测试发送"() {
        given:
        TimeProvider.clock = Clock.fixed(Instant.parse('2026-12-14T05:00:00Z'), ZoneOffset.UTC)
        Map<ChannelType, ChannelConfig> store = [:]
        def repo = Stub(ChannelConfigRepository) {
            findAll() >> { new ArrayList<>(store.values()) }
            save(_ as ChannelConfig) >> { ChannelConfig cfg ->
                store[cfg.getType()] = cfg
                return cfg
            }
        }
        def platformService = Stub(PlatformService) {
            profile() >> PlatformProfile.notInitialized().withInitialized(ZoneId.of('Asia/Shanghai'), TimeProvider.now())
            timezone() >> ZoneId.of('Asia/Shanghai')
            channels() >> { new ArrayList<>(store.values()) }
        }
        def tested = []
        ChannelTestGateway gateway = { ChannelType type, String subject, String content,
                                       List<String> recipients, long timeoutMs ->
            tested << [type: type, subject: subject, content: content, recipients: recipients]
            return ChannelDeliveryResult.success()
        }
        def management = new ChannelManagementService(repo, platformService, codec, gateway)
        def controller = new PlatformController(platformService, management)

        def userReq = new MockHttpServletRequest()
        userReq.setAttribute(RequestActor.ATTRIBUTE, new RequestActor('bob', 'USER'))
        def adminReq = new MockHttpServletRequest()
        adminReq.setAttribute(RequestActor.ATTRIBUTE, new RequestActor('root', 'SUPER_ADMIN'))

        when: "普通用户尝试读取配置视图"
        controller.channelConfigs(userReq)

        then:
        thrown(AuthorizationException)

        when: "普通用户尝试测试通道"
        controller.testChannel(userReq, 'FEISHU')

        then:
        thrown(AuthorizationException)

        when: "管理员保存飞书与 Telegram 凭据并测试发送"
        def saved = controller.updateChannels(adminReq, new ChannelsRequest(
                false, false, true, true,
                new EmailChannelConfigInput('', 465, '', '', '', [], false, true),
                new WebhookChannelConfigInput('', ''),
                new WebhookChannelConfigInput('https://open.feishu.cn/open-apis/bot/v2/hook/abc', 'fs-sec'),
                new TelegramChannelConfigInput('123:tg-tok', '-100888', '')))
        def testRes = controller.testChannel(adminReq, 'feishu')

        then:
        saved.getBody().getChannels().isFeishu()
        saved.getBody().getChannels().isTelegram()
        testRes.getBody().isOk()
        tested.size() == 1
        tested[0].type == ChannelType.FEISHU
        tested[0].content.contains('2026-12-14 13:00:00 (Asia/Shanghai)')
    }
}
