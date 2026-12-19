package com.neocat.trace.infra.clickhouse;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

import javax.sql.DataSource;

import com.google.common.collect.Lists;
import com.neocat.trace.infra.clickhouse.row.TraceRelationRow;
import com.neocat.trace.infra.clickhouse.row.TraceTreeRow;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/**
 * 原始树与 Trace 关系的 JDBC 实现（技术方案 06 §5–6、14 §3.2）。
 *
 * <p>SQL 全部参数化；表名与列名与 {@code 06-clickhouse-schema.sql} 一致。
 * 当 {@code messageId} 为 {@code <32hex>-<16hex>} 形态时，单树查询自动提取前缀 {@code trace_id}
 * 拼入 {@code WHERE trace_id = ? AND message_id = ?}，直接命中 ClickHouse 排序键第一列。
 */
public class JdbcRawTreeQuery implements RawTreeQuery {

    private static final int COMPOSITE_MESSAGE_ID_LENGTH = 49;

    private static final int TRACE_ID_LENGTH = 32;

    private final JdbcTemplate jdbc;

    public JdbcRawTreeQuery(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public void insertTree(TraceTreeRow row) {
        jdbc.update("""
                INSERT INTO neocat.nc_raw_tree
                  (service, instance, trace_id, message_id, root_message_id, parent_message_id,
                   caller_node_id, tree_timestamp, fingerprint, payload)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                row.getService(), row.getInstance(), row.getTraceId(), row.getMessageId(),
                row.getRootMessageId(), row.getParentMessageId(), row.getCallerNodeId(),
                Timestamp.from(row.getTreeTimestamp().truncatedTo(ChronoUnit.MILLIS)), row.getFingerprint(), row.getPayload());
    }

    @Override
    public void insertRelation(TraceRelationRow row) {
        jdbc.update("""
                INSERT INTO neocat.nc_trace_relation
                  (trace_id, message_id, root_message_id, parent_message_id, caller_node_id,
                   service, instance, tree_timestamp)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                row.getTraceId(), row.getMessageId(), row.getRootMessageId(),
                row.getParentMessageId(), row.getCallerNodeId(),
                row.getService(), row.getInstance(), Timestamp.from(row.getTreeTimestamp().truncatedTo(ChronoUnit.MILLIS)));
    }

    @Override
    public TraceTreeRow selectTree(String messageId) {
        String traceIdPrefix = extractTraceIdPrefix(messageId);
        List<TraceTreeRow> rows;
        if (Objects.nonNull(traceIdPrefix)) {
            rows = jdbc.query("""
                    SELECT service, instance, trace_id, message_id, root_message_id, parent_message_id,
                           caller_node_id, tree_timestamp, fingerprint, payload
                    FROM neocat.nc_raw_tree
                    WHERE trace_id = ? AND message_id = ?
                    ORDER BY tree_timestamp DESC
                    LIMIT 1
                    """, TREE_ROW_MAPPER, traceIdPrefix, messageId);
        } else {
            rows = jdbc.query("""
                    SELECT service, instance, trace_id, message_id, root_message_id, parent_message_id,
                           caller_node_id, tree_timestamp, fingerprint, payload
                    FROM neocat.nc_raw_tree
                    WHERE message_id = ?
                    ORDER BY tree_timestamp DESC
                    LIMIT 1
                    """, TREE_ROW_MAPPER, messageId);
        }
        return CollectionUtils.isEmpty(rows) ? null : rows.get(0);
    }

    @Override
    public List<TraceTreeRow> selectTreesByTraceId(String traceId) {
        return jdbc.query("""
                SELECT service, instance, trace_id, message_id, root_message_id, parent_message_id,
                       caller_node_id, tree_timestamp, fingerprint, payload
                FROM neocat.nc_raw_tree
                WHERE trace_id = ?
                ORDER BY tree_timestamp
                """, TREE_ROW_MAPPER, traceId);
    }

    @Override
    public List<TraceTreeRow> selectTreesByServiceAndRange(String service, Instant from, Instant to) {
        return jdbc.query("""
                SELECT service, instance, trace_id, message_id, root_message_id, parent_message_id,
                       caller_node_id, tree_timestamp, fingerprint, payload
                FROM neocat.nc_raw_tree
                WHERE service = ? AND tree_timestamp >= ? AND tree_timestamp < ?
                ORDER BY tree_timestamp DESC
                """, TREE_ROW_MAPPER, service,
                toDateTime64MillisBound(from), toDateTime64MillisBound(to));
    }

    @Override
    public boolean existsRelation(String messageId) {
        String traceIdPrefix = extractTraceIdPrefix(messageId);
        Integer count;
        if (Objects.nonNull(traceIdPrefix)) {
            count = jdbc.queryForObject("""
                    SELECT count() FROM neocat.nc_trace_relation WHERE trace_id = ? AND message_id = ?
                    """, Integer.class, traceIdPrefix, messageId);
        } else {
            count = jdbc.queryForObject("""
                    SELECT count() FROM neocat.nc_trace_relation WHERE message_id = ?
                    """, Integer.class, messageId);
        }
        return Objects.nonNull(count) && count > 0;
    }

    @Override
    public boolean existsRelationByTraceId(String traceId) {
        Integer count = jdbc.queryForObject("""
                SELECT count() FROM neocat.nc_trace_relation WHERE trace_id = ?
                """, Integer.class, traceId);
        return Objects.nonNull(count) && count > 0;
    }

    @Override
    public TraceRelationRow selectRelation(String messageId) {
        String traceIdPrefix = extractTraceIdPrefix(messageId);
        List<TraceRelationRow> rows;
        if (Objects.nonNull(traceIdPrefix)) {
            rows = jdbc.query("""
                    SELECT trace_id, message_id, root_message_id, parent_message_id, caller_node_id,
                           service, instance, tree_timestamp
                    FROM neocat.nc_trace_relation
                    WHERE trace_id = ? AND message_id = ?
                    ORDER BY tree_timestamp DESC
                    LIMIT 1
                    """, RELATION_ROW_MAPPER, traceIdPrefix, messageId);
        } else {
            rows = jdbc.query("""
                    SELECT trace_id, message_id, root_message_id, parent_message_id, caller_node_id,
                           service, instance, tree_timestamp
                    FROM neocat.nc_trace_relation
                    WHERE message_id = ?
                    ORDER BY tree_timestamp DESC
                    LIMIT 1
                    """, RELATION_ROW_MAPPER, messageId);
        }
        return CollectionUtils.isEmpty(rows) ? null : rows.get(0);
    }

    @Override
    public List<TraceRelationRow> selectRelationsByTraceId(String traceId) {
        return jdbc.query("""
                SELECT trace_id, message_id, root_message_id, parent_message_id, caller_node_id,
                       service, instance, tree_timestamp
                FROM neocat.nc_trace_relation
                WHERE trace_id = ?
                ORDER BY tree_timestamp
                """, RELATION_ROW_MAPPER, traceId);
    }

    @Override
    public List<String> deleteTreesOlderThan(Instant threshold) {
        List<String> ids = jdbc.queryForList("""
                SELECT message_id FROM neocat.nc_raw_tree WHERE tree_timestamp < ?
                """, String.class, toDateTime64MillisBound(threshold));

        if (CollectionUtils.isEmpty(ids)) {
            return Lists.newArrayList();
        }
        jdbc.update("ALTER TABLE neocat.nc_raw_tree DELETE WHERE tree_timestamp < ?",
                toDateTime64MillisBound(threshold));
        return ids;
    }

    private static Timestamp toDateTime64MillisBound(Instant instant) {
        Instant normalized = (instant.getNano() % 1_000_000) > 0
                ? instant.truncatedTo(ChronoUnit.MILLIS).plusMillis(1)
                : instant.truncatedTo(ChronoUnit.MILLIS);
        return Timestamp.from(normalized);
    }

    static String extractTraceIdPrefix(String messageId) {
        if (Objects.isNull(messageId) || messageId.length() != COMPOSITE_MESSAGE_ID_LENGTH
                || messageId.charAt(TRACE_ID_LENGTH) != '-') {
            return null;
        }
        for (int i = 0; i < COMPOSITE_MESSAGE_ID_LENGTH; i++) {
            if (i == TRACE_ID_LENGTH) {
                continue;
            }
            char c = messageId.charAt(i);
            boolean lowerHex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!lowerHex) {
                return null;
            }
        }
        return messageId.substring(0, TRACE_ID_LENGTH);
    }

    // ── 行映射 ───────────────────────────────────────────────

    private static final RowMapper<TraceTreeRow> TREE_ROW_MAPPER =
            (ResultSet rs, int rowNum) -> new TraceTreeRow(
                    rs.getString("service"),
                    rs.getString("instance"),
                    rs.getString("trace_id"),
                    rs.getString("message_id"),
                    rs.getString("root_message_id"),
                    rs.getString("parent_message_id"),
                    rs.getString("caller_node_id"),
                    rs.getTimestamp("tree_timestamp").toInstant(),
                    rs.getString("fingerprint"),
                    rs.getString("payload"));

    private static final RowMapper<TraceRelationRow> RELATION_ROW_MAPPER =
            (ResultSet rs, int rowNum) -> new TraceRelationRow(
                    rs.getString("trace_id"),
                    rs.getString("message_id"),
                    rs.getString("root_message_id"),
                    rs.getString("parent_message_id"),
                    rs.getString("caller_node_id"),
                    rs.getString("service"),
                    rs.getString("instance"),
                    rs.getTimestamp("tree_timestamp").toInstant());
}
