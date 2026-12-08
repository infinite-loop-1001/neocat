package com.neocat.trace.api.http.convert;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import com.google.common.collect.Lists;
import com.neocat.trace.api.http.dto.Node;
import com.neocat.trace.api.http.dto.Span;
import com.neocat.trace.api.http.dto.TraceResponse;
import com.neocat.trace.domain.tree.TraceNode;
import com.neocat.trace.domain.tree.TraceTreeNode;
import com.neocat.trace.domain.tree.result.AssemblyResult;

@Mapper(componentModel = "spring")
public interface TraceConvert {

    default TraceResponse response(String messageId, AssemblyResult result) {
        return new TraceResponse(messageId, false, result.usable()
                ? Lists.newArrayList(node(result.getRoot())) : Lists.newArrayList(),
                result.usable() ? result.getRoot().countMissing() : 0,
                result.usable() ? result.getRoot().countExpired() : 0);
    }

    @Mapping(target = "messageId", expression = "java(source.messageId())")
    @Mapping(target = "service", expression = "java(source.serviceName())")
    @Mapping(target = "instance", expression = "java(source.instanceId())")
    @Mapping(target = "availability", expression = "java(source.availability().name())")
    @Mapping(target = "reason", expression = "java(source.missingReason())")
    @Mapping(target = "treeTimestamp", expression = "java(source.treeTimestamp())")
    @Mapping(target = "spans", expression = "java(source.spans().stream().map(this::span).toList())")
    @Mapping(target = "children", expression = "java(source.children().stream().map(this::node).toList())")
    Node node(TraceTreeNode source);

    Span span(TraceNode source);
}
