package com.neocat.trace.domain.tree;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.google.common.collect.Maps;

/** 测试数据构造器（W3C traceId + 节点级 callerNodeId 模型）。 */
public final class TraceFixtures {

    public static final String DEFAULT_TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

    private TraceFixtures() {
    }

    public static TraceNode tx(String nodeId, String parentNodeId, String category, String name,
                               String status, long durationMs, long timestamp, String downstreamService) {
        return new TraceNode(nodeId, "TRANSACTION", category, name, status, timestamp, durationMs,
                null, Maps.newHashMap(), parentNodeId, downstreamService);
    }

    public static TraceNode tx(String nodeId, String category, String name,
                               String status, long durationMs, long timestamp) {
        return tx(nodeId, null, category, name, status, durationMs, timestamp, null);
    }

    public static TraceTree tree(String traceId, String messageId, String callerNodeId,
                                 String serviceName, String rootNodeId, Instant at) {
        return tree(traceId, messageId, callerNodeId, serviceName, serviceName + "-ip", rootNodeId, at);
    }

    public static TraceTree tree(String traceId, String messageId, String callerNodeId,
                                 String serviceName, String instanceId, String rootNodeId, Instant at) {
        return new TraceTree(traceId, messageId, callerNodeId.isEmpty() ? messageId : "", "",
                callerNodeId, serviceName, instanceId, at.toEpochMilli(), "fp-" + messageId,
                List.of(tx(rootNodeId, "URL", "/api", "0", 10L, at.toEpochMilli())));
    }

    public static TraceTree treeWithNodes(String traceId, String messageId, String callerNodeId,
                                          String serviceName, Instant at, List<TraceNode> nodes) {
        return new TraceTree(traceId, messageId, callerNodeId.isEmpty() ? messageId : "", "",
                callerNodeId, serviceName, serviceName + "-ip", at.toEpochMilli(), "fp-" + messageId, nodes);
    }

    public static TraceTree treeWithRemoteCall(String traceId, String messageId, String callerNodeId,
                                               String serviceName, String rootNodeId,
                                               String callNodeId, String downstream,
                                               long startMs, long durationMs) {
        TraceNode root = tx(rootNodeId, null, "URL", "/api", "0", 100L, startMs, null);
        TraceNode call = tx(callNodeId, rootNodeId, "CALL", "POST /" + downstream, "0",
                durationMs, startMs + 5, downstream);
        return treeWithNodes(traceId, messageId, callerNodeId, serviceName, Instant.ofEpochMilli(startMs),
                List.of(root, call));
    }

    public static TraceTree treeWithManyNodes(String traceId, String messageId, String callerNodeId,
                                              String serviceName, Instant at, int nodeCount) {
        List<TraceNode> nodes = new ArrayList<>();
        nodes.add(tx("root-" + messageId, null, "URL", "/api", "0", 100L, at.toEpochMilli(), null));
        for (int i = 1; i < nodeCount; i++) {
            nodes.add(tx("n-" + messageId + "-" + i, "root-" + messageId, "SQL", "sql-" + i,
                    "0", 5L, at.toEpochMilli() + i, null));
        }
        return treeWithNodes(traceId, messageId, callerNodeId, serviceName, at, nodes);
    }
}
