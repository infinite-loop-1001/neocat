package com.neocat.analysis.infra.job

import com.neocat.analysis.domain.schedule.ReportScheduler
import com.neocat.analysis.domain.bucket.ReportBucketSinkPort
import com.neocat.analysis.infra.store.MinuteBucketReader
import com.neocat.analysis.config.ReportConfig
import com.neocat.ingest.config.IngestConfig
import spock.lang.Specification
import java.time.*
import com.neocat.common.time.clock.TimeProvider

class DynamicReportScheduleSpec extends Specification {
    def cleanup() {
        TimeProvider.clock = Clock.systemUTC()
    }

    def "分钟调度读取新延迟，去重已刷分钟，延迟加大不倒退"() {
        given:
        def scheduler = Mock(ReportScheduler)
        def clock = Mock(Clock)
        clock.millis() >> { clock.instant().toEpochMilli() }
        TimeProvider.clock = clock
        def job = new ReportSchedulerJob(scheduler, Mock(ReportBucketSinkPort), Mock(MinuteBucketReader))
        clock.instant() >> Instant.parse('2026-10-03T12:02:30Z')

        when:
        job.flushMinute()
        job.flushMinute()

        then:
        1 * scheduler.flushCompletedMinute(Instant.parse('2026-10-03T12:02:25Z')) >> 1
        1 * scheduler.refreshLateHours(_, 2)

        when:
        ReportConfig.MINUTE_FLUSH_DELAY_SECONDS = 90
        job.flushMinute()

        then:
        0 * scheduler._

        when:
        clock.instant() >> Instant.parse('2026-10-03T12:05:30Z')
        IngestConfig.ACCEPT_LATE_HOURS = 3
        job.flushMinute()

        then:
        1 * scheduler.flushCompletedMinute(Instant.parse('2026-10-03T12:04:00Z')) >> 1
        1 * scheduler.refreshLateHours(_, 3)
    }

    def "失败分钟允许重试，不缓存配置值"() {
        given:
        def scheduler = Mock(ReportScheduler)
        TimeProvider.clock = Clock.fixed(Instant.parse('2026-10-03T12:02:30Z'), ZoneOffset.UTC)
        def job = new ReportSchedulerJob(scheduler, Mock(ReportBucketSinkPort), Mock(MinuteBucketReader))

        when:
        job.flushMinute()
        job.flushMinute()

        then:
        2 * scheduler.flushCompletedMinute(_) >> { throw new IllegalStateException('write failed') } >> 1
        1 * scheduler.refreshLateHours(_, 2)
    }

    def "定期滚动按平台固定时区触发且每周期仅执行一次"() {
        given:
        def scheduler = Mock(ReportScheduler)
        // 2026-10-04T16:16:00Z = Asia/Shanghai 2026-10-05 00:16 (周一，满足整点:02、日:05、周:10、月:15；未到 02:00 不触发清理)
        TimeProvider.clock = Clock.fixed(Instant.parse('2026-10-04T16:16:00Z'), ZoneOffset.UTC)
        def job = new ReportSchedulerJob(scheduler, Mock(ReportBucketSinkPort), Mock(MinuteBucketReader),
                { ZoneId.of('Asia/Shanghai') })

        when:
        job.tickPeriodicRollups()
        job.tickPeriodicRollups()

        then:
        1 * scheduler.rollupCompletedHour(_, false) >> 1
        1 * scheduler.refreshLateHours(_, _)
        2 * scheduler.rollupCompletedDay(_) >> 1
        1 * scheduler.rollupCompletedWeek(_) >> 1
        1 * scheduler.rollupCompletedMonth(_) >> 1
        0 * scheduler.evictExpired(_, _, _, _)
    }
}
