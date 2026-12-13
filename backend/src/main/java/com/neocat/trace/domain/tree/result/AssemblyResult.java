package com.neocat.trace.domain.tree.result;

import java.util.List;
import java.util.Objects;

import com.google.common.collect.Lists;
import com.neocat.trace.domain.tree.TraceTreeNode;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.apache.commons.collections4.CollectionUtils;
import org.springframework.modulith.NamedInterface;

/**
 * 跨服务 Trace 组合结果。
 */
@NamedInterface("trace")
@Getter
@EqualsAndHashCode
@ToString
public class AssemblyResult {

    private final String traceId;

    private final String focusMessageId;

    private final List<TraceTreeNode> roots;

    private final long missingTrees;

    private final long expiredTrees;

    private final boolean truncated;

    private final boolean expired;

    private final boolean missing;

    public AssemblyResult(String traceId, String focusMessageId, List<TraceTreeNode> roots,
                          long missingTrees, long expiredTrees, boolean truncated,
                          boolean expired, boolean missing) {
        this.traceId = traceId;
        this.focusMessageId = focusMessageId;
        this.roots = Objects.isNull(roots) ? Lists.newArrayList() : roots;
        this.missingTrees = missingTrees;
        this.expiredTrees = expiredTrees;
        this.truncated = truncated;
        this.expired = expired;
        this.missing = missing;
    }

    public boolean usable() {
        return CollectionUtils.isNotEmpty(roots);
    }
}
