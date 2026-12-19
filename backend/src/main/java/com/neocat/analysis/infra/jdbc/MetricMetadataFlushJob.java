package com.neocat.analysis.infra.jdbc;

import com.neocat.common.time.clock.TimeProvider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.neocat.analysis.domain.metric.MetricLabelMetadata;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.*;
import com.neocat.ingest.config.IngestConfig;
import org.apache.commons.collections4.CollectionUtils;
import com.neocat.analysis.domain.metric.MetricHourRank;
import java.sql.Timestamp;
import java.time.temporal.ChronoUnit;
import javax.sql.DataSource;
import org.springframework.context.annotation.DependsOn;

@Component
@DependsOn("ingestConfig")
public class MetricMetadataFlushJob {
    private final MetricLabelMetadata memory;

    private final JdbcTemplate jdbc;

    // fixme: 统一用 Json 序列化/反序列静态工具
    private final ObjectMapper json;

    private final MetricHourRank rank;

    public MetricMetadataFlushJob(MetricLabelMetadata memory, @Qualifier("clickHouseDataSource") DataSource source,
                                  ObjectMapper json, MetricHourRank rank) {
        this.memory = memory; this.jdbc = new JdbcTemplate(source); this.json = json;
        this.rank = rank;
    }
    @Scheduled(cron = "10 * * * * *")
    public void flush() {
        Instant now = TimeProvider.now();
        var entries = memory.entries(Instant.EPOCH, now.plusSeconds(3600));
        if (CollectionUtils.isEmpty(entries)) return;
        List<Object[]> rows = entries.stream().map(e -> {
            try { return new Object[] { e.getService(), e.getMetric(), Timestamp.from(e.getHour().truncatedTo(ChronoUnit.SECONDS)), e.getCanonicalLabels(),
                    json.writeValueAsString(e.getLabels()), e.isMerged() ? 1 : 0, e.getVersion(), e.getSource() }; }
            catch (Exception ex) { throw new IllegalStateException("Metric metadata serialization failed", ex); }
        }).toList();
        jdbc.batchUpdate("""
                INSERT INTO neocat.nc_metric_label_metadata (service, metric_name, hour, labels, labels_json, merged, version, source)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, rows);
        // Keep completed hours available through the normal hourly rollup grace period.
        Instant boundary = now.minusSeconds(Math.max(2, IngestConfig.ACCEPT_LATE_HOURS) * 3600L)
                .truncatedTo(ChronoUnit.HOURS);
        memory.clearBefore(boundary);
        rank.clearBefore(boundary);
    }
}
