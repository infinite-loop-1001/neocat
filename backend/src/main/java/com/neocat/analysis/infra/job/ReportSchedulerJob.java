package com.neocat.analysis.infra.job;

import com.neocat.analysis.config.ReportConfig;
import com.neocat.analysis.domain.bucket.AggregatedRow;
import com.neocat.analysis.domain.bucket.AggregationLevel;
import com.neocat.analysis.domain.bucket.ReportBucketSinkPort;
import com.neocat.analysis.domain.schedule.ReportScheduler;
import com.neocat.analysis.infra.store.MinuteBucketReader;
import com.neocat.common.time.clock.TimeProvider;
import com.neocat.ingest.config.IngestConfig;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 报表滚动调度（PRD 00 §10、PRD 03 §2.1，链路 23）。
 *
 * <p>把 {@link ReportScheduler} 的编排接到定时器上。所有自然小时/日/周/月边界与清理窗口
 * 均按**平台固定时区**（{@code platformZone}）而非 JVM 默认时区判定：
 * <pre>
 * 每分钟 +延迟        刷入上一个完成分钟
 * 整点后 :02          分钟桶 → 小时桶，并释放该小时内存
 * 每日 00:05          小时桶 → 日桶
 * 周一 00:10          小时桶 → 周桶
 * 每月 1 日 00:15     小时桶 → 月桶
 * 每日 02:00          按留存期清理超期桶
 * </pre>
 *
 * <p>每个任务都独立 try/catch：一个任务的失败不应让其他滚动任务停止。
 * 所有任务都只处理**已结束**的时间片，因此重复触发是安全的（幂等）。
 */
@Component
@DependsOn({"ingestConfig", "reportConfig"})
public class ReportSchedulerJob {

    private static final Logger log = LoggerFactory.getLogger(ReportSchedulerJob.class);

    private final ReportScheduler scheduler;

    private final ReportBucketSinkPort sink;

    private final MinuteBucketReader reader;

    private final Supplier<ZoneId> platformZone;

    private volatile long lastFlushedMinute;

    private volatile Instant lastRolledHour;

    private volatile LocalDate lastRolledDay;

    private volatile LocalDate lastRolledWeek;

    private volatile YearMonth lastRolledMonth;

    private volatile LocalDate lastEvictedDay;

    public ReportSchedulerJob(ReportScheduler scheduler, ReportBucketSinkPort sink,
                              MinuteBucketReader reader) {
        this(scheduler, sink, reader, () -> ZoneOffset.UTC);
    }

    @Autowired
    public ReportSchedulerJob(ReportScheduler scheduler, ReportBucketSinkPort sink,
                              MinuteBucketReader reader, Supplier<ZoneId> platformZone) {
        this.scheduler = scheduler;
        this.sink = sink;
        this.reader = reader;
        this.platformZone = Objects.requireNonNull(platformZone, "platformZone");
        this.lastFlushedMinute = Long.MIN_VALUE;
    }

    /** 每秒检查动态延迟；同一已完成分钟只刷一次，失败允许下次重试。 */
    @Scheduled(fixedDelay = 1000)
    public synchronized void flushMinute() {
        Instant ready = TimeProvider.now().minusSeconds(ReportConfig.MINUTE_FLUSH_DELAY_SECONDS);
        long minute = ready.truncatedTo(ChronoUnit.MINUTES).toEpochMilli();
        if (minute <= lastFlushedMinute) {
            return;
        }
        runSafely("分钟落库", () -> {
            int written = scheduler.flushCompletedMinute(ready);
            scheduler.refreshLateHours(TimeProvider.now(), IngestConfig.ACCEPT_LATE_HOURS);
            lastFlushedMinute = minute;
            if (written > 0) {
                log.debug("已落库 {} 个分钟桶", written);
            }
        });
    }

    /**
     * 按平台固定时区检查并触发小时/日/周/月滚动与每日留存清理。
     * 避免 Spring {@code cron} 默认绑定 JVM 本地时区导致自然日/周/月偏移。
     */
    @Scheduled(fixedDelay = 30_000)
    public synchronized void tickPeriodicRollups() {
        ZonedDateTime now = TimeProvider.now().atZone(platformZone.get());

        Instant currentHour = now.truncatedTo(ChronoUnit.HOURS).toInstant();
        if (now.getMinute() >= 2 && !Objects.equals(currentHour, lastRolledHour)) {
            if (runSafely("小时聚合并释放内存", this::executeRollupHour)) {
                lastRolledHour = currentHour;
            }
        }

        LocalDate today = now.toLocalDate();
        if ((now.getHour() > 0 || now.getMinute() >= 5) && !Objects.equals(today, lastRolledDay)) {
            if (runSafely("日聚合", this::executeRollupDay)) {
                lastRolledDay = today;
            }
        }

        LocalDate weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        boolean pastWeekTrigger = !Objects.equals(today, weekStart) || now.getHour() > 0 || now.getMinute() >= 10;
        if (pastWeekTrigger && !Objects.equals(weekStart, lastRolledWeek)) {
            if (runSafely("周聚合", this::executeRollupWeek)) {
                lastRolledWeek = weekStart;
            }
        }

        YearMonth thisMonth = YearMonth.from(today);
        boolean pastMonthTrigger = today.getDayOfMonth() > 1 || now.getHour() > 0 || now.getMinute() >= 15;
        if (pastMonthTrigger && !Objects.equals(thisMonth, lastRolledMonth)) {
            if (runSafely("月聚合", this::executeRollupMonth)) {
                lastRolledMonth = thisMonth;
            }
        }

        if (now.getHour() >= 2 && !Objects.equals(today, lastEvictedDay)) {
            if (runSafely("留存清理", this::executeEvictExpired)) {
                lastEvictedDay = today;
            }
        }
    }

    /** 整点聚合：小时结束后 2 分钟执行。 */
    public void rollupHour() {
        runSafely("小时聚合并释放内存", this::executeRollupHour);
    }

    /** 日聚合：平台时区每日 00:05。 */
    public void rollupDay() {
        runSafely("日聚合", this::executeRollupDay);
    }

    /** 周聚合：平台时区周一 00:10（周一为自然周边界）。 */
    public void rollupWeek() {
        runSafely("周聚合", this::executeRollupWeek);
    }

    /** 月聚合：平台时区每月 1 日 00:15。 */
    public void rollupMonth() {
        runSafely("月聚合", this::executeRollupMonth);
    }

    /**
     * 留存清理：平台时区每日 02:00。
     *
     * <p>三条留存线由运行参数决定，因此调整 Apollo 即可改变保留策略，
     * 不需要改代码或重启。
     */
    public void evictExpired() {
        runSafely("留存清理", this::executeEvictExpired);
    }

    private void executeRollupHour() {
        int written = scheduler.rollupCompletedHour(TimeProvider.now(), false);
        scheduler.refreshLateHours(TimeProvider.now(), IngestConfig.ACCEPT_LATE_HOURS);
        // Yesterday's final hour can still receive late observations after the initial
        // daily job. Rebuild its versioned snapshot after the late-hour refresh.
        scheduler.rollupCompletedDay(TimeProvider.now());
        log.info("小时聚合完成，写入 {} 行", written);
    }

    private void executeRollupDay() {
        log.info("日聚合完成，写入 {} 行", scheduler.rollupCompletedDay(TimeProvider.now()));
    }

    private void executeRollupWeek() {
        log.info("周聚合完成，写入 {} 行", scheduler.rollupCompletedWeek(TimeProvider.now()));
    }

    private void executeRollupMonth() {
        log.info("月聚合完成，写入 {} 行", scheduler.rollupCompletedMonth(TimeProvider.now()));
    }

    private void executeEvictExpired() {
        var result = scheduler.evictExpired(TimeProvider.now(),
                ReportConfig.MINUTE_RETENTION_DAYS,
                ReportConfig.HOUR_RETENTION_DAYS,
                ReportConfig.LONG_TERM_RETENTION_MONTHS);
        log.info("留存清理完成：分钟桶 {} 行、小时桶 {} 行、日周月 {} 行",
                result.getMinuteBuckets(), result.getHourBuckets(), result.getLongTermBuckets());
    }

    /** 任务包一层异常隔离，保证单个任务失败不影响其他滚动任务。 */
    private boolean runSafely(String taskName, Runnable task) {
        try {
            task.run();
            return true;
        } catch (Throwable t) {
            log.error("{} 失败，已跳过本次执行", taskName, t);
            return false;
        }
    }

    /**
     * 手动触发一次完整滚动（运维用）。
     *
     * <p>用于补齐因停机造成的缺口：按顺序重放各层级聚合。
     */
    public void catchUp() {
        rollupHour();
        rollupDay();
        rollupWeek();
        rollupMonth();
    }

    /** 读取某层级的桶行（运维诊断用）。 */
    public List<AggregatedRow> readBuckets(AggregationLevel level, Instant from, Instant to) {
        return sink.readBuckets(level, from, to);
    }

    /** 当前小时内存中的序列数（运维诊断用）。 */
    public Map<String, Long> currentHourSeries() {
        return reader.seriesCountByService();
    }
}
