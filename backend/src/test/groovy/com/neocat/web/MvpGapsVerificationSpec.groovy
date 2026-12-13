package com.neocat.web

import com.neocat.alert.api.http.AlertController
import com.neocat.alert.api.http.convert.AlertConvert
import com.neocat.alert.api.http.dto.rule.AlertDraft
import com.neocat.alert.api.http.dto.rule.ConditionDraft
import com.neocat.alert.api.http.dto.rule.TargetDraft
import com.neocat.alert.domain.AlertLifecycleService
import com.neocat.alert.domain.AlertRuleService
import com.neocat.alert.domain.PreviewService
import com.neocat.alert.domain.entity.AlertRule
import com.neocat.alert.domain.entity.vo.rule.AlertChannel
import com.neocat.alert.domain.entity.vo.rule.AlertScope
import com.neocat.alert.domain.entity.vo.rule.AlertTarget
import com.neocat.alert.domain.entity.vo.rule.Combinator
import com.neocat.alert.domain.entity.vo.rule.Comparator
import com.neocat.alert.domain.entity.vo.rule.Condition
import com.neocat.alert.domain.gateway.RecipientGateway
import com.neocat.alert.domain.recipient.RecipientService
import com.neocat.alert.domain.repository.AlertRuleRepository
import com.neocat.common.error.ErrorCode
import com.neocat.common.error.exception.AuthorizationException
import com.neocat.common.error.exception.BusinessRuleException
import com.neocat.common.http.context.RequestActor
import com.neocat.dashboard.api.http.convert.DashboardConvert
import com.neocat.dashboard.api.http.dto.card.CardDraft
import com.neocat.dashboard.api.http.dto.card.Threshold
import com.neocat.dashboard.api.internal.CardReferences
import com.neocat.dashboard.domain.access.OrgAccessGateway
import com.neocat.dashboard.domain.card.Card
import com.neocat.dashboard.domain.card.CardService
import com.neocat.dashboard.domain.card.ThresholdDirection
import com.neocat.dashboard.domain.dashboard.Dashboard
import com.neocat.dashboard.domain.dashboard.DashboardRepository
import com.neocat.dashboard.domain.event.CardEventPublisher
import com.neocat.identity.api.http.IdentityController
import com.neocat.identity.api.http.auth.SessionInterceptor
import com.neocat.identity.api.http.auth.SessionWebConfiguration
import com.neocat.identity.domain.account.AccountRepository
import com.neocat.identity.domain.account.AccountService
import com.neocat.identity.domain.auth.AuthenticationService
import com.neocat.identity.domain.auth.PasswordHasher
import com.neocat.identity.domain.auth.ServiceAvailability
import com.neocat.identity.domain.session.SessionRepository
import com.neocat.platform.api.http.PlatformController
import com.neocat.platform.api.http.dto.profile.ChannelsRequest
import com.neocat.platform.api.http.dto.profile.SlowThresholdsRequest
import com.neocat.platform.api.internal.PlatformReadModel
import com.neocat.platform.domain.profile.PlatformService
import com.neocat.query.domain.stat.Stat
import jakarta.servlet.http.Cookie
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.mapstruct.factory.Mappers
import org.springframework.web.servlet.config.annotation.InterceptorRegistration
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import spock.lang.Specification

class MvpGapsVerificationSpec extends Specification {

    HttpServletRequest requestAs(String userAccount, String role) {
        def req = Stub(HttpServletRequest) {
            getAttribute(RequestActor.ATTRIBUTE) >> new RequestActor(userAccount, role)
        }
        return req
    }

    def "会话拦截器配置放行 /api/v1/ingest 以便 SDK 按独立令牌上报"() {
        given:
        def interceptor = Stub(SessionInterceptor)
        def registration = Mock(InterceptorRegistration)
        def registry = Mock(InterceptorRegistry)

        when:
        new SessionWebConfiguration(interceptor).addInterceptors(registry)

        then:
        1 * registry.addInterceptor(interceptor) >> registration
        1 * registration.addPathPatterns('/api/**') >> registration
        1 * registration.excludePathPatterns('/api/v1/ingest') >> registration
    }

    def "登出同时吊销数据库中的当前会话"() {
        given:
        def sessions = Mock(SessionRepository)
        def auth = new AuthenticationService(Stub(AccountRepository), sessions, Stub(PasswordHasher))
        def controller = new IdentityController(auth, Stub(AccountService), Stub(ServiceAvailability))
        def req = Stub(HttpServletRequest) {
            getCookies() >> ([new Cookie(SessionInterceptor.SESSION_COOKIE, 'sess-42')] as Cookie[])
        }
        def res = Mock(HttpServletResponse)

        when:
        controller.logout(req, res)

        then:
        1 * sessions.invalidate('sess-42')
        1 * res.addCookie({ it.name == SessionInterceptor.SESSION_COOKIE && it.maxAge == 0 })
    }

    def "非管理员不能修改平台慢阈值和通道开关"() {
        given:
        def controller = new PlatformController(Mock(PlatformService))
        def userReq = requestAs('alice', 'USER')

        when:
        controller.updateSlowThresholds(userReq, new SlowThresholdsRequest(1000, 100, 1000, 50))

        then:
        def e1 = thrown(AuthorizationException)
        e1.code() == ErrorCode.FORBIDDEN

        when:
        controller.updateChannels(userReq, new ChannelsRequest(true, false, false))

        then:
        def e2 = thrown(AuthorizationException)
        e2.code() == ErrorCode.FORBIDDEN
    }

    def "卡片创建与更新完整保留阈值线"() {
        given:
        def convert = Mappers.getMapper(DashboardConvert)
        def repo = Mock(DashboardRepository) {
            findById(10L) >> new Dashboard(10L, 7L, 'board', 0)
            saveCard(_) >> { Card c -> c }
        }
        def access = Stub(OrgAccessGateway) { isEffectiveMember('alice', 7L) >> true }
        def service = new CardService(repo, access, Stub(CardEventPublisher))
        def draft = new CardDraft('order', 'TRANSACTION', 'URL', '/orders', null, 'hits', 'RECENT_24H',
                [new Threshold('ABOVE', 120.5G)])

        when:
        def converted = convert.card(draft, 10L)
        def saved = service.createCard('alice', 10L, converted)

        then:
        saved.getThresholdLines().size() == 1
        saved.getThresholdLines()[0].getDirection() == ThresholdDirection.ABOVE
        saved.getThresholdLines()[0].getValue() == 120.5G
    }

    def "告警列表隔离无权限组织规则，通道读取平台状态，保存拒绝未启用通道与未引用组织目标"() {
        given:
        def serviceRule = new AlertRule(1L, AlertScope.SERVICE, null, 'svc-rule', '',
                AlertTarget.rawMetric('order', 'TRANSACTION', 'URL', '/a'),
                Combinator.AND, 1, [new Condition(Stat.HITS, Comparator.GT, 1G)],
                ['alice'], [AlertChannel.EMAIL], false, false)
        def myOrgRule = new AlertRule(2L, AlertScope.ORGANIZATION, 7L, 'my-org', '',
                AlertTarget.cardResult(11L, 'order', 'TRANSACTION', 'URL', '/a', [Stat.HITS]),
                Combinator.AND, 1, [new Condition(Stat.HITS, Comparator.GT, 1G)],
                ['alice'], [AlertChannel.EMAIL], false, false)
        def otherOrgRule = new AlertRule(3L, AlertScope.ORGANIZATION, 9L, 'other-org', '',
                AlertTarget.cardResult(12L, 'order', 'TRANSACTION', 'URL', '/b', [Stat.HITS]),
                Combinator.AND, 1, [new Condition(Stat.HITS, Comparator.GT, 1G)],
                ['bob'], [AlertChannel.EMAIL], false, false)
        def repo = Stub(AlertRuleRepository) {
            findAll() >> [serviceRule, myOrgRule, otherOrgRule]
            findById(3L) >> otherOrgRule
        }
        def gateway = Stub(RecipientGateway) {
            isEnabled(_) >> true
            isEffectiveMember('alice', 7L) >> true
            isEffectiveMember('alice', 9L) >> false
            effectiveLeaves('alice') >> ([7L] as Set)
        }
        def platform = Stub(PlatformReadModel) {
            channelEnabled('EMAIL') >> true
            channelEnabled('DINGTALK') >> false
            channelEnabled('FEISHU') >> false
        }
        def cardRefs = Stub(CardReferences) {
            cardExistsInOrg(7L, 11L) >> true
            cardExistsInOrg(7L, 99L) >> false
        }
        def controller = new AlertController(repo, Stub(AlertRuleService), Stub(AlertLifecycleService),
                Stub(PreviewService), new RecipientService(repo, gateway), gateway,
                Mappers.getMapper(AlertConvert), platform, cardRefs)
        def aliceReq = requestAs('alice', 'USER')

        when: "列表只看到服务告警与自己有权限的组织告警"
        def listed = controller.list(aliceReq, null, null).body

        then:
        listed*.getId() == [1L, 2L]

        when: "通道接口反映平台开关"
        def channels = controller.channels().body

        then:
        channels.find { it.getChannel() == 'EMAIL' }.isAvailable()
        !channels.find { it.getChannel() == 'DINGTALK' }.isAvailable()

        when: "保存使用未启用通道被拒绝"
        def badChannelDraft = new AlertDraft('SERVICE', null, 'r', '',
                new TargetDraft('RAW_METRIC', 0L, 'order', 'TRANSACTION', 'URL', '/a', []),
                'AND', 1, [new ConditionDraft('HITS', 'GT', 1G)], ['alice'], ['DINGTALK'])
        controller.save(aliceReq, badChannelDraft)

        then:
        def e1 = thrown(AuthorizationException)
        e1.code() == ErrorCode.CHANNEL_UNAVAILABLE

        when: "组织告警引用未挂在该叶子的卡片被拒绝"
        def badTargetDraft = new AlertDraft('ORGANIZATION', 7L, 'r', '',
                new TargetDraft('CARD_RESULT', 99L, 'order', 'TRANSACTION', 'URL', '/a', ['HITS']),
                'AND', 1, [new ConditionDraft('HITS', 'GT', 1G)], ['alice'], ['EMAIL'])
        controller.save(aliceReq, badTargetDraft)

        then:
        def e2 = thrown(BusinessRuleException)
        e2.code() == ErrorCode.TARGET_NOT_REFERENCED

        when: "非成员尝试启用其他组织规则被拒绝"
        controller.enable(aliceReq, 3L)

        then:
        def e3 = thrown(AuthorizationException)
        e3.code() == ErrorCode.NOT_ORG_MEMBER
    }
}
