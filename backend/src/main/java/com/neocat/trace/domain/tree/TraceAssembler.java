package com.neocat.trace.domain.tree;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import com.neocat.trace.domain.tree.result.AssemblyResult;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;

/**
 * 跨服务 Trace 组合器（Tree Merge / move-splice 语义，技术方案 14 §4.2）。
 *
 * <p>核心契约：
 * <ol>
 *   <li>每棵 {@link TraceTree} 是一个独立完整的单服务 MessageTree；</li>
 *   <li>组装期按 {@code traceId} 捞出同链路的全部留存期内 MessageTree；</li>
 *   <li>先为每棵树构建本地消息节点树，再按 {@code 下游 MessageTree.callerNodeId == 上游 Transaction.nodeId}
 *       将整棵下游本地树直接移接（move/splice）到上游对应调用事务节点的 {@code children} 中；</li>
 *   <li>对携带 {@code downstreamService} 但未挂接到下游子树的调用事务，
 *       仅一次性查询关系索引精确区分 {@code EXPIRED} 与 {@code MISSING}，并在该调用节点下方挂载占位子树。</li>
 * </ol>
 */
@NamedInterface("trace")
@Service
public class TraceAssembler {

    static final int MAX_TREES = 200;

    static final int MAX_NODES = 20_000;

    private final RawTreeStore store;

    public TraceAssembler(RawTreeStore store) {
        this.store = store;
    }

    public AssemblyResult assemble(String id, Instant now, Duration retention) {
        if (Objects.isNull(id) || id.isBlank()) {
            return new AssemblyResult("", null, Lists.newArrayList(), 0, 0, false, false, true);
        }
        String traceId;
        String focusMessageId = null;
        List<TraceTree> fetched = Lists.newArrayList();

        List<TraceTree> byTrace = store.findByTraceId(id);
        if (CollectionUtils.isNotEmpty(byTrace)) {
            traceId = id;
            fetched.addAll(byTrace);
        } else {
            TraceTree seed = store.findByMessageId(id);
            if (Objects.isNull(seed)) {
                boolean ever = store.everExistedByTraceId(id) || store.everExisted(id);
                return ever
                        ? new AssemblyResult(id, null, Lists.newArrayList(), 0, 0, false, true, false)
                        : new AssemblyResult(id, null, Lists.newArrayList(), 0, 0, false, false, true);
            }
            if (isExpired(seed.getTreeTimestamp(), now, retention)) {
                return new AssemblyResult(seed.effectiveTraceId(), seed.getMessageId(),
                        Lists.newArrayList(), 0, 0, false, true, false);
            }
            traceId = seed.effectiveTraceId();
            focusMessageId = seed.getMessageId();
            List<TraceTree> siblings = store.findByTraceId(traceId);
            if (CollectionUtils.isNotEmpty(siblings)) {
                fetched.addAll(siblings);
            }
            boolean seedPresent = fetched.stream()
                    .anyMatch(t -> Objects.equals(t.getMessageId(), seed.getMessageId()));
            if (!seedPresent) {
                fetched.add(seed);
            }
        }

        List<TraceTree> activeTrees = Lists.newArrayList();
        for (TraceTree tree : fetched) {
            if (!isExpired(tree.getTreeTimestamp(), now, retention)) {
                activeTrees.add(tree);
            }
        }
        if (CollectionUtils.isEmpty(activeTrees)) {
            return new AssemblyResult(traceId, focusMessageId, Lists.newArrayList(), 0, 0, false, true, false);
        }

        activeTrees.sort(Comparator.comparingLong(TraceTree::getTreeTimestamp)
                .thenComparing(TraceTree::getMessageId));

        boolean truncated = false;
        List<TraceTree> bounded = Lists.newArrayList();
        int totalNodes = 0;
        for (TraceTree tree : activeTrees) {
            int treeNodeCount = CollectionUtils.isEmpty(tree.getNodes()) ? 1 : tree.getNodes().size();
            if (bounded.size() >= MAX_TREES || (totalNodes + treeNodeCount > MAX_NODES && CollectionUtils.isNotEmpty(bounded))) {
                truncated = true;
                break;
            }
            bounded.add(tree);
            totalNodes += treeNodeCount;
        }

        Map<String, TraceTreeNode> txByNodeId = Maps.newLinkedHashMap();
        Map<String, TraceTreeNode> txByTreeAndNodeId = Maps.newLinkedHashMap();
        Map<String, TraceTreeNode> localRootByMessageId = Maps.newLinkedHashMap();
        List<BuiltTree> builtTrees = Lists.newArrayList();
        List<TraceTreeNode> callNodes = Lists.newArrayList();

        for (TraceTree tree : bounded) {
            BuiltTree built = buildLocalTree(tree, txByNodeId, txByTreeAndNodeId, callNodes);
            builtTrees.add(built);
            if (CollectionUtils.isNotEmpty(built.localRoots)) {
                localRootByMessageId.putIfAbsent(tree.getMessageId(), built.localRoots.get(0));
            }
        }

        List<TraceTreeNode> roots = Lists.newArrayList();
        Map<String, TraceTreeNode> parentMap = Maps.newHashMap();
        for (BuiltTree built : builtTrees) {
            TraceTreeNode caller = resolveCaller(
                    built.tree.getParentMessageId(), built.tree.getCallerNodeId(),
                    txByTreeAndNodeId, txByNodeId, localRootByMessageId);
            boolean attached = false;
            if (Objects.nonNull(caller) && !Objects.equals(caller.getMessageId(), built.tree.getMessageId())) {
                for (TraceTreeNode localRoot : built.localRoots) {
                    if (!wouldCreateCycle(caller, localRoot, parentMap)) {
                        caller.addChild(localRoot);
                        parentMap.put(localRoot.getMessageId(), caller);
                        attached = true;
                    } else {
                        roots.add(localRoot);
                    }
                }
            }
            if (!attached) {
                roots.addAll(built.localRoots);
            }
        }

        attachPlaceholders(traceId, callNodes);

        long missingTrees = 0;
        long expiredTrees = 0;
        for (TraceTreeNode root : roots) {
            missingTrees += root.countMissingTrees();
            expiredTrees += root.countExpiredTrees();
        }
        return new AssemblyResult(traceId, focusMessageId, roots, missingTrees, expiredTrees, truncated, false, false);
    }

    private BuiltTree buildLocalTree(TraceTree tree, Map<String, TraceTreeNode> txByNodeId,
                                     Map<String, TraceTreeNode> txByTreeAndNodeId,
                                     List<TraceTreeNode> callNodes) {
        List<TraceNode> rawNodes = tree.getNodes();
        if (CollectionUtils.isEmpty(rawNodes)) {
            TraceTreeNode synthetic = new TraceTreeNode(
                    tree.getMessageId(), null, tree.getMessageId(),
                    tree.getServiceName(), tree.getInstanceId(),
                    "TRANSACTION", "URL", tree.getServiceName(), "0",
                    tree.getTreeTimestamp(), 0L, "", null,
                    NodeAvailability.PRESENT, null, true);
            List<TraceTreeNode> single = Lists.newArrayList();
            single.add(synthetic);
            return new BuiltTree(tree, single);
        }

        Set<String> localIds = Sets.newHashSet();
        for (TraceNode node : rawNodes) {
            localIds.add(node.getNodeId());
        }

        Map<String, TraceTreeNode> localMap = Maps.newLinkedHashMap();
        List<TraceTreeNode> localRoots = Lists.newArrayList();

        for (TraceNode node : rawNodes) {
            boolean isRoot = Objects.isNull(node.getParentNodeId())
                    || node.getParentNodeId().isBlank()
                    || !localIds.contains(node.getParentNodeId())
                    || Objects.equals(node.getParentNodeId(), node.getNodeId());
            TraceTreeNode merged = new TraceTreeNode(
                    node.getNodeId(),
                    isRoot ? null : node.getParentNodeId(),
                    tree.getMessageId(),
                    tree.getServiceName(),
                    tree.getInstanceId(),
                    node.getKind(),
                    node.getCategory(),
                    node.getName(),
                    node.getStatus(),
                    node.getTimestamp(),
                    node.getDurationMs(),
                    Objects.isNull(node.getDetail()) ? "" : node.getDetail(),
                    node.getDownstreamService(),
                    NodeAvailability.PRESENT,
                    null,
                    isRoot);
            localMap.putIfAbsent(node.getNodeId(), merged);
            if (Objects.equals("TRANSACTION", node.getKind())) {
                txByNodeId.putIfAbsent(node.getNodeId(), merged);
                txByTreeAndNodeId.putIfAbsent(treeNodeKey(tree.getMessageId(), node.getNodeId()), merged);
                if (Objects.nonNull(node.getDownstreamService()) && !node.getDownstreamService().isBlank()) {
                    callNodes.add(merged);
                }
            }
        }

        for (TraceNode node : rawNodes) {
            TraceTreeNode current = localMap.get(node.getNodeId());
            if (current.isTreeRoot()) {
                localRoots.add(current);
            } else {
                TraceTreeNode parent = localMap.get(node.getParentNodeId());
                if (Objects.nonNull(parent) && !Objects.equals(parent, current)) {
                    parent.addChild(current);
                } else {
                    localRoots.add(current);
                }
            }
        }

        if (CollectionUtils.isEmpty(localRoots)) {
            localRoots.add(localMap.values().iterator().next());
        }
        return new BuiltTree(tree, localRoots);
    }

    private void attachPlaceholders(String traceId, List<TraceTreeNode> callNodes) {
        List<TraceTreeNode> unmatched = Lists.newArrayList();
        for (TraceTreeNode callNode : callNodes) {
            if (!callNode.hasCrossServiceChild()) {
                unmatched.add(callNode);
            }
        }
        if (CollectionUtils.isEmpty(unmatched)) {
            return;
        }

        List<TraceRelation> relations = store.relationsByTraceId(traceId);
        Map<String, List<TraceRelation>> byCaller = Maps.newHashMap();
        if (CollectionUtils.isNotEmpty(relations)) {
            for (TraceRelation relation : relations) {
                if (relation.hasCaller()) {
                    byCaller.computeIfAbsent(relation.getCallerNodeId(), k -> Lists.newArrayList()).add(relation);
                }
            }
        }

        for (TraceTreeNode callNode : unmatched) {
            String downstream = callNode.getDownstreamService();
            TraceRelation expiredRelation = findMatchingRelation(byCaller.get(callNode.getNodeId()), downstream);
            if (Objects.nonNull(expiredRelation)) {
                callNode.addChild(new TraceTreeNode(
                        expiredRelation.getMessageId(), null, expiredRelation.getMessageId(),
                        expiredRelation.getServiceName(), expiredRelation.getInstanceId(),
                        "TRANSACTION", "CALL", expiredRelation.getServiceName(), "ERROR",
                        expiredRelation.getTreeTimestamp(), 0L, "", null,
                        NodeAvailability.EXPIRED, "该子树已超过留存期，原始树不可用", true));
            } else {
                String missingId = "missing:" + downstream + ":" + callNode.getNodeId();
                callNode.addChild(new TraceTreeNode(
                        missingId, null, missingId,
                        downstream, "",
                        "TRANSACTION", "CALL", downstream, "ERROR",
                        callNode.getTimestamp(), 0L, "", null,
                        NodeAvailability.MISSING, "调用方已记录该下游调用，但未收到其 MessageTree", true));
            }
        }
    }

    private TraceRelation findMatchingRelation(List<TraceRelation> candidates, String downstream) {
        if (CollectionUtils.isEmpty(candidates)) {
            return null;
        }
        for (TraceRelation candidate : candidates) {
            if (Objects.equals(downstream, candidate.getServiceName())) {
                return candidate;
            }
        }
        return candidates.get(0);
    }

    private boolean wouldCreateCycle(TraceTreeNode caller, TraceTreeNode childRoot,
                                     Map<String, TraceTreeNode> parentMap) {
        String targetMessageId = childRoot.getMessageId();
        TraceTreeNode cursor = caller;
        Set<String> seen = Sets.newHashSet();
        while (Objects.nonNull(cursor) && seen.add(cursor.getMessageId())) {
            if (Objects.equals(cursor.getMessageId(), targetMessageId)) {
                return true;
            }
            cursor = parentMap.get(cursor.getMessageId());
        }
        return false;
    }

    private TraceTreeNode resolveCaller(String parentMessageId, String callerNodeId,
                                        Map<String, TraceTreeNode> txByTreeAndNodeId,
                                        Map<String, TraceTreeNode> txByNodeId,
                                        Map<String, TraceTreeNode> localRootByMessageId) {
        boolean hasParent = Objects.nonNull(parentMessageId) && !parentMessageId.isBlank();
        boolean hasCaller = Objects.nonNull(callerNodeId) && !callerNodeId.isBlank();
        if (hasParent && hasCaller) {
            TraceTreeNode exact = txByTreeAndNodeId.get(treeNodeKey(parentMessageId, callerNodeId));
            if (Objects.nonNull(exact)) {
                return exact;
            }
        }
        if (hasCaller) {
            TraceTreeNode byNode = txByNodeId.get(callerNodeId);
            if (Objects.nonNull(byNode)) {
                return byNode;
            }
        }
        if (hasParent) {
            return localRootByMessageId.get(parentMessageId);
        }
        return null;
    }

    private String treeNodeKey(String messageId, String nodeId) {
        return messageId + ":" + nodeId;
    }

    private boolean isExpired(long treeTimestamp, Instant now, Duration retention) {
        Instant at = Instant.ofEpochMilli(treeTimestamp);
        return at.isBefore(now.minus(retention));
    }

    private static final class BuiltTree {

        private final TraceTree tree;

        private final List<TraceTreeNode> localRoots;

        private BuiltTree(TraceTree tree, List<TraceTreeNode> localRoots) {
            this.tree = tree;
            this.localRoots = localRoots;
        }
    }
}
