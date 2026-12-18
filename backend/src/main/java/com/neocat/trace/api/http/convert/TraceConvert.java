package com.neocat.trace.api.http.convert;

import java.util.Objects;

import com.google.common.collect.Lists;
import com.neocat.trace.api.http.dto.MessageNodeDto;
import com.neocat.trace.api.http.dto.MessageTreeResponse;
import com.neocat.trace.api.http.dto.TraceNodeDto;
import com.neocat.trace.api.http.dto.TraceResponse;
import com.neocat.trace.domain.tree.TraceNode;
import com.neocat.trace.domain.tree.TraceTree;
import com.neocat.trace.domain.tree.TraceTreeNode;
import com.neocat.trace.domain.tree.result.AssemblyResult;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

@Mapper(componentModel = "spring")
public interface TraceConvert {

    default MessageTreeResponse messageTreeResponse(TraceTree tree) {
        return new MessageTreeResponse(
                tree.getMessageId(),
                tree.effectiveTraceId(),
                tree.getRootMessageId(),
                tree.getParentMessageId(),
                tree.getCallerNodeId(),
                tree.getServiceName(),
                tree.getInstanceId(),
                tree.getTreeTimestamp(),
                false,
                tree.getNodes().stream().map(this::messageNode).toList());
    }

    @Mapping(target = "detail", source = "detail", qualifiedByName = "safeDetail")
    MessageNodeDto messageNode(TraceNode source);

    default TraceResponse response(AssemblyResult result) {
        return new TraceResponse(
                result.getTraceId(),
                result.getFocusMessageId(),
                false,
                result.getMissingTrees(),
                result.getExpiredTrees(),
                result.isTruncated(),
                result.usable()
                        ? result.getRoots().stream().map(this::traceNode).toList()
                        : Lists.newArrayList());
    }

    @Mapping(target = "service", source = "serviceName")
    @Mapping(target = "instance", source = "instanceId")
    @Mapping(target = "availability", expression = "java(source.getAvailability().name())")
    @Mapping(target = "reason", source = "missingReason")
    @Mapping(target = "detail", source = "detail", qualifiedByName = "safeDetail")
    @Mapping(target = "children", expression = "java(source.getChildren().stream().map(this::traceNode).toList())")
    TraceNodeDto traceNode(TraceTreeNode source);

    @Named("safeDetail")
    default String safeDetail(String detail) {
        return Objects.isNull(detail) ? "" : detail;
    }
}
