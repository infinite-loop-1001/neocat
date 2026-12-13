package com.neocat.alert.application.handler;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.neocat.alert.config.AlertConfig;
import com.neocat.alert.domain.entity.vo.rule.AlertChannel;
import com.neocat.alert.domain.entity.vo.source.MinutePoint;
import com.neocat.alert.domain.event.AlertTriggeredEvent;
import com.neocat.platform.api.internal.ChannelDeliveryResult;
import com.neocat.platform.api.internal.NotificationDispatcher;
import com.neocat.platform.api.internal.PlatformReadModel;
import com.neocat.query.domain.stat.Stat;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 告警触发外部通知处理器（PRD 06 §9–§11）。
 *
 * <p>消费 {@link AlertTriggeredEvent} 并按通道投递：
 * <ul>
 *   <li>无有效收件人时跳过发送；</li>
 *   <li>单通道发送失败仅记录平台运行日志，不中断其他通道，不落触发历史；</li>
 *   <li>支持通过 {@code neocat.alert.dedup-per-minute} 按分钟级去重。</li>
 * </ul>
 */
@Slf4j
@Component
public class AlertNotificationEventHandler {

    private static final DateTimeFormatter MINUTE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private static final long DEFAULT_TIMEOUT_MS = 5000L;

    private final NotificationDispatcher dispatcher;

    private final PlatformReadModel platformReadModel;

    private final Cache<String, Boolean> deliveredKeys;

    public AlertNotificationEventHandler(NotificationDispatcher dispatcher, PlatformReadModel platformReadModel) {
        this.dispatcher = dispatcher;
        this.platformReadModel = platformReadModel;
        this.deliveredKeys = Caffeine.newBuilder()
                .expireAfterWrite(Duration.ofMinutes(5))
                .maximumSize(10_000)
                .build();
    }

    @EventListener
    public void on(AlertTriggeredEvent event) {
        if (Objects.isNull(event)) {
            return;
        }
        if (CollectionUtils.isEmpty(event.getRecipients())) {
            log.debug("告警规则 {}（{}）无有效接收人，跳过外部发送", event.getRuleName(), event.getRuleId());
            return;
        }
        if (CollectionUtils.isEmpty(event.getChannels())) {
            log.debug("告警规则 {}（{}）未配置发送通道，跳过外部发送", event.getRuleName(), event.getRuleId());
            return;
        }

        ZoneId zone = resolveZone();
        String subject = formatSubject(event);
        String content = formatContent(event, zone);
        long timeoutMs = resolveTimeoutMs();
        boolean dedupEnabled = Boolean.TRUE.equals(AlertConfig.DEDUP_PER_MINUTE);

        for (AlertChannel channel : event.getChannels()) {
            if (Objects.isNull(channel)) {
                continue;
            }
            String dedupKey = event.getRuleId() + ":" + event.getTriggeredAt() + ":" + channel.name();
            if (dedupEnabled && Objects.nonNull(deliveredKeys.getIfPresent(dedupKey))) {
                log.debug("告警规则 {} 通道 {} 在 {} 已发送，按分钟去重跳过",
                        event.getRuleId(), channel.name(), event.getTriggeredAt());
                continue;
            }
            try {
                ChannelDeliveryResult result = dispatcher.send(
                        channel.name(), subject, content, event.getRecipients(), timeoutMs);
                if (Objects.nonNull(result) && result.isDelivered()) {
                    if (dedupEnabled) {
                        deliveredKeys.put(dedupKey, Boolean.TRUE);
                    }
                    log.info("告警规则 {}（{}）已通过 {} 发送", event.getRuleName(), event.getRuleId(), channel.name());
                } else {
                    String summary = Objects.isNull(result) ? "未知结果" : result.getErrorSummary();
                    log.warn("告警规则 {}（{}）通过 {} 发送失败：{}",
                            event.getRuleName(), event.getRuleId(), channel.name(), summary);
                }
            } catch (RuntimeException e) {
                log.warn("告警规则 {}（{}）通过 {} 发送异常：{}",
                        event.getRuleName(), event.getRuleId(), channel.name(), e.getClass().getSimpleName());
            }
        }
    }

    private ZoneId resolveZone() {
        ZoneId zone = Objects.isNull(platformReadModel) ? null : platformReadModel.timezone();
        return Objects.nonNull(zone) ? zone : ZoneId.of("Asia/Shanghai");
    }

    private long resolveTimeoutMs() {
        Long configured = AlertConfig.NOTIFY_TIMEOUT_MS;
        return Objects.nonNull(configured) && configured > 0 ? configured : DEFAULT_TIMEOUT_MS;
    }

    private String formatSubject(AlertTriggeredEvent event) {
        String name = Objects.requireNonNullElse(event.getRuleName(), "未命名规则");
        return "[NeoCat 告警] " + name;
    }

    private String formatContent(AlertTriggeredEvent event, ZoneId zone) {
        StringBuilder sb = new StringBuilder();
        sb.append("规则：").append(Objects.requireNonNullElse(event.getRuleName(), ""));
        if (Objects.nonNull(event.getRuleId())) {
            sb.append(" (#").append(event.getRuleId()).append(")");
        }
        if (Objects.nonNull(event.getTriggeredAt())) {
            String triggeredText = MINUTE_FORMAT.format(Instant.ofEpochMilli(event.getTriggeredAt()).atZone(zone));
            sb.append("\n触发时间：").append(triggeredText).append(" (").append(zone.getId()).append(")");
        }
        if (Objects.nonNull(event.getWindowSize())) {
            sb.append("\n连续窗口：").append(event.getWindowSize()).append(" 分钟");
        }
        sb.append("\n接收人：").append(String.join(", ", event.getRecipients()));
        if (CollectionUtils.isNotEmpty(event.getTriggerPoints())) {
            sb.append("\n窗口明细：");
            List<MinutePoint> ordered = event.getTriggerPoints().stream()
                    .filter(Objects::nonNull)
                    .sorted(Comparator.comparingLong(MinutePoint::getMinute))
                    .toList();
            for (MinutePoint point : ordered) {
                String minuteText = MINUTE_FORMAT.format(Instant.ofEpochMilli(point.getMinute()).atZone(zone));
                sb.append("\n- ").append(minuteText).append(" -> ").append(formatValues(point.getValues()));
            }
        }
        return sb.toString();
    }

    private String formatValues(Map<Stat, BigDecimal> values) {
        if (MapUtils.isEmpty(values)) {
            return "-";
        }
        return values.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().name()))
                .map(entry -> entry.getKey().name() + "=" + formatDecimal(entry.getValue()))
                .collect(Collectors.joining(", "));
    }

    private String formatDecimal(BigDecimal value) {
        if (Objects.isNull(value)) {
            return "null";
        }
        return value.stripTrailingZeros().toPlainString();
    }
}
