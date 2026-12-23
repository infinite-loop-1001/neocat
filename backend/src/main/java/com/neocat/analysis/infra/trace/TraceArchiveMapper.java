package com.neocat.analysis.infra.trace;

import java.util.Objects;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import com.neocat.ingest.domain.tree.MessageTree;
import com.neocat.ingest.domain.tree.RawNode;
import com.neocat.trace.domain.tree.TraceNode;
import com.neocat.trace.domain.tree.TraceTree;

/**
 * 保留全部原始节点及其父节点 ID，不在归档过程中重新计算层级或报表指标。
 */
@Mapper(componentModel = "spring")
public interface TraceArchiveMapper {

    @Mapping(target = "fingerprint", source = "fingerprint")
    @Mapping(target = "traceId", expression = "java(traceIdOf(tree))")
    @Mapping(target = "parentMessageId", expression = "java(parentMessageIdOf(tree))")
    @Mapping(target = "callerNodeId", expression = "java(callerNodeIdOf(tree))")
    TraceTree tree(MessageTree tree, String fingerprint);

    default String traceIdOf(MessageTree tree) {
        if (Objects.nonNull(tree.getTraceId()) && !tree.getTraceId().isBlank()) {
            return tree.getTraceId();
        }
        return Objects.isNull(tree.getMessageId()) ? "" : tree.getMessageId();
    }

    default String parentMessageIdOf(MessageTree tree) {
        return Objects.isNull(tree.getParentMessageId()) || tree.getParentMessageId().isBlank()
                ? "" : tree.getParentMessageId();
    }

    default String callerNodeIdOf(MessageTree tree) {
        return Objects.isNull(tree.getCallerNodeId()) || tree.getCallerNodeId().isBlank()
                ? "" : tree.getCallerNodeId();
    }

    @Mapping(target = "detail", expression = "java(detail(node))")
    @Mapping(target = "exceptionName", expression = "java(exceptionName(node))")
    @Mapping(target = "downstreamService", source = "remoteCall.downstreamService")
    TraceNode node(RawNode node);

    default String exceptionName(RawNode node) {
        if (Objects.isNull(node.getException())) {
            return null;
        }
        String name = node.getException().getExceptionName();
        return Objects.isNull(name) || name.isBlank() ? null : name;
    }

    default String detail(RawNode node) {
        if (Objects.isNull(node.getException())) {
            return null;
        }
        return Objects.requireNonNullElse(node.getException().getExceptionMessage(), "") + "\n"
                + Objects.requireNonNullElse(node.getException().getStackTrace(), "");
    }
}
