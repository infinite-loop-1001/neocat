package com.neocat.alert.application.handler

import com.neocat.alert.config.AlertConfig
import com.neocat.alert.domain.entity.vo.rule.AlertChannel
import com.neocat.alert.domain.entity.vo.source.MinutePoint
import com.neocat.alert.domain.event.AlertTriggeredEvent
import com.neocat.platform.api.internal.ChannelDeliveryResult
import com.neocat.platform.api.internal.NotificationDispatcher
import com.neocat.platform.api.internal.PlatformReadModel
import com.neocat.query.domain.stat.Stat
import spock.lang.Specification

import java.time.Instant
import java.time.ZoneId

class AlertNotificationEventHandlerSpec extends Specification {

    def cleanup() {
        AlertConfig.NOTIFY_TIMEOUT_MS = 5000L
        AlertConfig.DEDUP_PER_MINUTE = true
    }

    PlatformReadModel platform = Stub(PlatformReadModel) {
        timezone() >> ZoneId.of('Asia/Shanghai')
    }

    def "无有效接收人时不发送外部通知（PRD 06 §9）"() {
        given:
        NotificationDispatcher dispatcher = Mock()
        def handler = new AlertNotificationEventHandler(dispatcher, platform)
        def event = AlertTriggeredEvent.builder()
                .ruleId(1L)
                .ruleName('订单失败率')
                .recipients([])
                .channels([AlertChannel.FEISHU, AlertChannel.TELEGRAM])
                .triggeredAt(Instant.parse('2026-12-14T05:00:00Z').toEpochMilli())
                .windowSize(2)
                .triggerPoints([])
                .build()

        when:
        handler.on(event)

        then:
        0 * dispatcher._
    }

    def "多通道分发时单通道抛异常或失败不阻断其余通道，并按平台时区格式化正文"() {
        given:
        AlertConfig.NOTIFY_TIMEOUT_MS = 4500L
        AlertConfig.DEDUP_PER_MINUTE = false
        def delivered = []
        NotificationDispatcher dispatcher = Stub() {
            send('FEISHU', _, _, _, _) >> { throw new IllegalStateException('network timeout') }
            send('DINGTALK', _, _, _, _) >> ChannelDeliveryResult.failure('errcode 310000')
            send('TELEGRAM', _ as String, _ as String, _ as List, _ as Long) >> {
                String ch, String subject, String content, List<String> recipients, long timeout ->
                    delivered << [channel: ch, subject: subject, content: content, recipients: recipients, timeout: timeout]
                    return ChannelDeliveryResult.success()
            }
        }
        def handler = new AlertNotificationEventHandler(dispatcher, platform)
        long t1 = Instant.parse('2026-12-14T04:59:00Z').toEpochMilli()
        long t2 = Instant.parse('2026-12-14T05:00:00Z').toEpochMilli()
        def event = AlertTriggeredEvent.builder()
                .ruleId(9L)
                .ruleName('支付超时率')
                .recipients(['alice', 'bob'])
                .channels([AlertChannel.FEISHU, AlertChannel.DINGTALK, AlertChannel.TELEGRAM])
                .triggeredAt(t2)
                .windowSize(2)
                .triggerPoints([
                        new MinutePoint(t2, [(Stat.FAILURE_RATE): new BigDecimal('0.1200')]),
                        new MinutePoint(t1, [(Stat.FAILURE_RATE): new BigDecimal('0.0800')])
                ])
                .build()

        when:
        handler.on(event)

        then:
        noExceptionThrown()
        delivered.size() == 1
        delivered[0].channel == 'TELEGRAM'
        delivered[0].timeout == 4500L
        delivered[0].subject == '[NeoCat 告警] 支付超时率'
        delivered[0].recipients == ['alice', 'bob']
        def body = delivered[0].content as String
        body.contains('2026-12-14 13:00 (Asia/Shanghai)')
        body.contains('连续窗口：2 分钟')
        body.contains('接收人：alice, bob')
        body.indexOf('12:59 -> FAILURE_RATE=0.08') < body.indexOf('13:00 -> FAILURE_RATE=0.12')
    }

    def "开启分钟级去重后同一规则同一分钟同一通道只发送一次，下一分钟正常发送"() {
        given:
        AlertConfig.DEDUP_PER_MINUTE = true
        NotificationDispatcher dispatcher = Mock()
        def handler = new AlertNotificationEventHandler(dispatcher, platform)
        long t1 = Instant.parse('2026-12-14T05:00:00Z').toEpochMilli()
        long t2 = Instant.parse('2026-12-14T05:01:00Z').toEpochMilli()
        def first = AlertTriggeredEvent.builder()
                .ruleId(7L).ruleName('r').recipients(['alice']).channels([AlertChannel.FEISHU])
                .triggeredAt(t1).windowSize(1).triggerPoints([]).build()
        def nextMinute = AlertTriggeredEvent.builder()
                .ruleId(7L).ruleName('r').recipients(['alice']).channels([AlertChannel.FEISHU])
                .triggeredAt(t2).windowSize(1).triggerPoints([]).build()

        when:
        handler.on(first)
        handler.on(first)
        handler.on(nextMinute)

        then:
        2 * dispatcher.send('FEISHU', _, _, ['alice'], _) >> ChannelDeliveryResult.success()
    }
}
