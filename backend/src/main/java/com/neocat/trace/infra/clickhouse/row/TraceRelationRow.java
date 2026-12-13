package com.neocat.trace.infra.clickhouse.row;

import java.time.Instant;
import java.util.Objects;

import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

/**
 * Trace 关系行（{@code nc_trace_relation}）。
 */
@Getter
@EqualsAndHashCode
@ToString
public class TraceRelationRow {

    private final String traceId;

    private final String messageId;

    private final String rootMessageId;

    private final String parentMessageId;

    private final String callerNodeId;

    private final String service;

    private final String instance;

    private final Instant treeTimestamp;

    public TraceRelationRow(String messageId, String rootMessageId,
                            String parentMessageId, String service, String instance, Instant treeTimestamp) {
        this(Objects.nonNull(rootMessageId) && !rootMessageId.isBlank() ? rootMessageId : messageId,
                messageId, rootMessageId, parentMessageId, "", service, instance, treeTimestamp);
    }

    public TraceRelationRow(String traceId, String messageId, String rootMessageId,
                            String parentMessageId, String callerNodeId,
                            String service, String instance, Instant treeTimestamp) {
        this.traceId = Objects.isNull(traceId) ? "" : traceId;
        this.messageId = messageId;
        this.rootMessageId = Objects.isNull(rootMessageId) ? "" : rootMessageId;
        this.parentMessageId = Objects.isNull(parentMessageId) ? "" : parentMessageId;
        this.callerNodeId = Objects.isNull(callerNodeId) ? "" : callerNodeId;
        this.service = service;
        this.instance = instance;
        this.treeTimestamp = treeTimestamp;
    }
}
