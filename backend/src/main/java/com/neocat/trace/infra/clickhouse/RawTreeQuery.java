package com.neocat.trace.infra.clickhouse;

import java.time.Instant;
import java.util.List;

import com.neocat.trace.domain.tree.TraceRelation;
import com.neocat.trace.infra.clickhouse.row.TraceRelationRow;
import com.neocat.trace.infra.clickhouse.row.TraceTreeRow;
import org.springframework.lang.Nullable;

/**
 * 原始树与 Trace 关系的存储查询（技术方案 06 §5–6、14 §3.2）。
 *
 * <p>把 SQL 与行映射集中在此，使 {@link ClickHouseRawTreeStore} 只负责装配，
 * 转换规则可离线验证（不需要真实 ClickHouse）。
 */
public interface RawTreeQuery {

    void insertTree(TraceTreeRow row);

    void insertRelation(TraceRelationRow row);

    @Nullable
    TraceTreeRow selectTree(String messageId);

    List<TraceTreeRow> selectTreesByTraceId(String traceId);

    List<TraceTreeRow> selectTreesByServiceAndRange(String service, Instant from, Instant to);

    /** 关系索引查询：不受树清理影响。 */
    boolean existsRelation(String messageId);

    /** 该 traceId 是否存在关系索引记录。 */
    boolean existsRelationByTraceId(String traceId);

    @Nullable
    TraceRelationRow selectRelation(String messageId);

    List<TraceRelationRow> selectRelationsByTraceId(String traceId);

    /** 删除超过阈值的树本体，返回被删除的 messageId。 */
    List<String> deleteTreesOlderThan(Instant threshold);

    /** 便捷转换：关系行 → 领域对象。 */
    static TraceRelation toDomain(TraceRelationRow row) {
        return new TraceRelation(
                row.getTraceId(), row.getMessageId(), row.getRootMessageId(),
                row.getParentMessageId(), row.getCallerNodeId(),
                row.getService(), row.getInstance(), row.getTreeTimestamp().toEpochMilli());
    }
}
