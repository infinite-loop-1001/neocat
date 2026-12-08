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
    @Mapping(target = "rootMessageId", expression = "java(rootId(tree))")
    TraceTree tree(MessageTree tree, String fingerprint);

    default String rootId(MessageTree tree) {
        return Objects.isNull(tree.getRootMessageId()) || tree.getRootMessageId().isBlank()
                ? tree.getMessageId() : tree.getRootMessageId();
    }

    @Mapping(target = "detail", expression = "java(detail(node))")
    @Mapping(target = "downstreamService", source = "remoteCall.downstreamService")
    TraceNode node(RawNode node);

    default String detail(RawNode node) {
        if (Objects.isNull(node.getException())) {
            return null;
        }
        return Objects.requireNonNullElse(node.getException().getExceptionMessage(), "") + "\n"
                + Objects.requireNonNullElse(node.getException().getStackTrace(), "");
    }
}
