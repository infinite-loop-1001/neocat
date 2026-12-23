package com.neocat.common.time.range;

import com.neocat.common.time.bucket.Granularity;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Locale;
import java.util.Objects;
import org.springframework.modulith.NamedInterface;

/**
 * `range` 查询参数解析（技术方案 03-api-contract.md §4.1）。
 *
 * <p>契约里 `range` 有三种写法，都必须支持：
 * <ul>
 *   <li><b>快捷范围</b>：{@code RECENT_1H}、{@code RECENT_24H}、{@code TODAY}、{@code THIS_WEEK}；</li>
 *   <li><b>固定周期</b>：{@code HOUR:<epoch millis>}、{@code DAY:<yyyy-MM-dd>}、
 *       {@code WEEK:<yyyy-MM-dd>}、{@code MONTH:<yyyy-MM>}。</li>
 *   <li><b>任意区间</b>：{@code SPAN:<fromEpochMillis>:<toEpochMillis>}，左闭右开。
 *       详情页用它表达 {@code yyyy-MM-dd HH:mm:ss} 起止。</li>
 * </ul>
 *
 * <p>固定周期是「前后翻页」这类窗口导航的载体：调用方给出对齐后的窗口起点，
 * 服务端据此返回该自然周期，而不是永远返回最近一小时。
 *
 * <p>无法识别或取值非法时一律回退到 {@code RECENT_1H}，不向调用方抛 500——
 * 时间参数写错不应该让整个报表页报错。
 */
@NamedInterface("time")
public class RangeParams {

    private RangeParams() {
    }
    /**
     * @param raw 原始参数，可为 null
     * @param now 计算快捷范围用的当前时刻
     * @return 解析结果；无法识别时返回 {@code RECENT_1H}
     */
    public static RangeSpec parse(String raw, Instant now) {
        String value = Objects.isNull(raw) ? "" : raw.trim();

        int colon = value.indexOf(':');
        if (colon > 0) {
            String head = value.substring(0, colon).toUpperCase(Locale.ROOT);
            String tail = value.substring(colon + 1);
            try {
                switch (head) {
                    case "HOUR":
                        return new Hour(Instant.ofEpochMilli(Long.parseLong(tail)));
                    case "DAY":
                        return new Day(LocalDate.parse(tail));
                    case "WEEK":
                        return new Week(LocalDate.parse(tail));
                    case "MONTH":
                        return new Month(YearMonth.parse(tail));
                    case "SPAN":
                        return parseSpan(tail);
                    default:
                        break;
                }
            } catch (RuntimeException ignored) {
                // 取值格式不合法：按未知范围处理
                return quick(value, now);
            }
        }

        return quick(value, now);
    }
    private static RangeSpec quick(String value, Instant now) {
        RangeQuick target = switch (value.toUpperCase(Locale.ROOT)) {
            case "RECENT_3H" -> RangeQuick.RECENT_3H;
            case "RECENT_6H" -> RangeQuick.RECENT_6H;
            case "RECENT_12H" -> RangeQuick.RECENT_12H;
            case "RECENT_24H" -> RangeQuick.RECENT_24H;
            case "TODAY" -> RangeQuick.TODAY;
            case "THIS_WEEK" -> RangeQuick.THIS_WEEK;
            default -> RangeQuick.RECENT_1H;
        };
        return new QuickRange(target, now);
    }

    /** {@code fromMillis:toMillis}。终点不晚于起点时抛出，由调用方回退到最近 1 小时。 */
    private static Explicit parseSpan(String tail) {
        int split = tail.indexOf(':');
        if (split <= 0 || split >= tail.length() - 1) {
            throw new IllegalArgumentException("SPAN 缺少起止");
        }
        long fromMillis = Long.parseLong(tail.substring(0, split).trim());
        long toMillis = Long.parseLong(tail.substring(split + 1).trim());
        if (toMillis <= fromMillis) {
            throw new IllegalArgumentException("SPAN 终点必须晚于起点");
        }
        Instant from = Instant.ofEpochMilli(fromMillis);
        Instant to = Instant.ofEpochMilli(toMillis);
        return new Explicit(from, to, Granularity.forDuration(Duration.between(from, to)));
    }
}
