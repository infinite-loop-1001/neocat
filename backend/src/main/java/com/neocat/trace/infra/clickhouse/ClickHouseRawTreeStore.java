package com.neocat.trace.infra.clickhouse;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.neocat.trace.domain.tree.RawTreeStore;
import com.neocat.trace.domain.tree.TraceRelation;
import com.neocat.trace.domain.tree.TraceTree;
import com.neocat.trace.infra.clickhouse.row.TraceRelationRow;
import com.neocat.trace.infra.clickhouse.row.TraceTreeRow;
import org.springframework.stereotype.Repository;

/**
 * 基于 ClickHouse 的原始树存储（技术方案 06 §5–6、14 §3.2）。
 */
@Repository
public class ClickHouseRawTreeStore implements RawTreeStore {

    private final RawTreeQuery query;

    private final TreePayloadCodec codec;

    public ClickHouseRawTreeStore(RawTreeQuery query, TreePayloadCodec codec) {
        this.query = query;
        this.codec = codec;
    }

    @Override
    public void save(TraceTree tree) {
        String effectiveTraceId = tree.effectiveTraceId();
        String rootMessageId = Objects.isNull(tree.getRootMessageId()) ? "" : tree.getRootMessageId();
        String parentMessageId = Objects.isNull(tree.getParentMessageId()) ? "" : tree.getParentMessageId();
        String callerNodeId = Objects.isNull(tree.getCallerNodeId()) ? "" : tree.getCallerNodeId();

        query.insertTree(new TraceTreeRow(
                tree.getServiceName(),
                tree.getInstanceId(),
                effectiveTraceId,
                tree.getMessageId(),
                rootMessageId,
                parentMessageId,
                callerNodeId,
                Instant.ofEpochMilli(tree.getTreeTimestamp()),
                tree.getFingerprint(),
                codec.encode(tree.getNodes())));

        query.insertRelation(new TraceRelationRow(
                effectiveTraceId,
                tree.getMessageId(),
                rootMessageId,
                parentMessageId,
                callerNodeId,
                tree.getServiceName(),
                tree.getInstanceId(),
                Instant.ofEpochMilli(tree.getTreeTimestamp())));
    }

    @Override
    public TraceTree findByMessageId(String messageId) {
        var row = query.selectTree(messageId);
        return Objects.isNull(row) ? null : toDomain(row);
    }

    @Override
    public List<TraceTree> findByTraceId(String traceId) {
        return query.selectTreesByTraceId(traceId).stream().map(this::toDomain).toList();
    }

    @Override
    public boolean everExisted(String messageId) {
        return query.existsRelation(messageId);
    }

    @Override
    public boolean everExistedByTraceId(String traceId) {
        return query.existsRelationByTraceId(traceId);
    }

    @Override
    public TraceRelation relationOf(String messageId) {
        var row = query.selectRelation(messageId);
        return Objects.isNull(row) ? null : RawTreeQuery.toDomain(row);
    }

    @Override
    public List<TraceRelation> relationsByTraceId(String traceId) {
        return query.selectRelationsByTraceId(traceId).stream()
                .map(RawTreeQuery::toDomain)
                .toList();
    }

    @Override
    public String fingerprintOf(String messageId) {
        var row = query.selectTree(messageId);
        return Objects.isNull(row) ? null : row.getFingerprint();
    }

    @Override
    public List<TraceTree> findByServiceAndTimeRange(String service, long from, long to) {
        return query.selectTreesByServiceAndRange(service,
                        Instant.ofEpochMilli(from), Instant.ofEpochMilli(to)).stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public List<String> evictTreesOlderThan(Instant threshold) {
        return new ArrayList<>(query.deleteTreesOlderThan(threshold));
    }

    private TraceTree toDomain(TraceTreeRow row) {
        return new TraceTree(
                row.getTraceId(),
                row.getMessageId(),
                row.getRootMessageId(),
                row.getParentMessageId(),
                row.getCallerNodeId(),
                row.getService(),
                row.getInstance(),
                row.getTreeTimestamp().toEpochMilli(),
                row.getFingerprint(),
                codec.decode(row.getPayload()));
    }
}
