package com.neocat.query.infra.port;

import com.neocat.analysis.domain.analyzer.SlowThresholdProvider;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.platform.domain.profile.SlowThresholds;

import com.neocat.trace.domain.sample.Sample;
import com.neocat.trace.domain.sample.SampleService;
import com.neocat.trace.config.TraceConfig;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import com.neocat.trace.domain.sample.SampleQuery;

/**
 * 取样读取口（PRD 03 §11）。
 *
 * <p>由 trace 模块实现；查询层只依赖该抽象，因此「原始树不可用」不会影响汇总报表。
 */
@FunctionalInterface
public interface SamplePort {

    /**
     * 按事件时间倒序返回最近 N 条取样。
     *
     * @param service 服务
     * @param type    分类（URL / SQL / …）
     * @param name    名称
     * @param from    起点（含）
     * @param to      终点（不含）
     * @param limit   条数上限（PRD 一期默认 30）
     */
    List<Sample> samples(String service, String type, String name, Instant from, Instant to, int limit);

    /**
     * 基于 trace 模块的默认实现。
     *
     * <p>同时承担两件事：组装查询条件，以及按留存期判定
     * {@code traceAvailable}（超过留存期的条目仍返回，但不可下钻）。
     */
    static SamplePort of(SampleService sampleService) {
        return of(sampleService, null);
    }

    /**
     * Problem 的 type 是 EXCEPTION / SLOW_*。这类查询按归类规则找 Logview，
     * 慢类耗时下限取当前平台阈值；未注入时用平台默认值。
     */
    static SamplePort of(SampleService sampleService, SlowThresholdProvider thresholds) {
        SlowThresholds defaults = SlowThresholds.defaults();
        return (service, type, name, from, to, limit) -> {
            String problemCategory = problemCategoryOf(type);
            return sampleService.samples(
                    new SampleQuery(service, Objects.isNull(problemCategory) ? type : null, name, null,
                            from.toEpochMilli(), to.toEpochMilli(), problemCategory, limit,
                            minDurationOf(problemCategory, thresholds, defaults)),
                    TimeProvider.now(),
                    Duration.ofDays(TraceConfig.RETENTION_DAYS));
        };
    }

    private static String problemCategoryOf(String type) {
        if (Objects.isNull(type)) {
            return null;
        }
        return switch (type.toUpperCase(Locale.ROOT)) {
            case "EXCEPTION", "SLOW_URL", "SLOW_SQL", "SLOW_CALL", "SLOW_CACHE" -> type.toUpperCase(Locale.ROOT);
            default -> null;
        };
    }

    private static Long minDurationOf(String problemCategory, SlowThresholdProvider thresholds, SlowThresholds defaults) {
        if (Objects.isNull(problemCategory) || Objects.equals(problemCategory, "EXCEPTION")) {
            return null;
        }
        int configured = switch (problemCategory) {
            case "SLOW_URL" -> Objects.isNull(thresholds) ? defaults.getUrlMs() : thresholds.urlMs();
            case "SLOW_SQL" -> Objects.isNull(thresholds) ? defaults.getSqlMs() : thresholds.sqlMs();
            case "SLOW_CALL" -> Objects.isNull(thresholds) ? defaults.getCallMs() : thresholds.callMs();
            case "SLOW_CACHE" -> Objects.isNull(thresholds) ? defaults.getCacheMs() : thresholds.cacheMs();
            default -> 0;
        };
        return (long) configured;
    }
}
