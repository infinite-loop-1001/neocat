package com.neocat.trace.domain.tree.result;

import java.util.Objects;

import com.neocat.trace.domain.tree.TraceTree;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;
import org.springframework.modulith.NamedInterface;

/**
 * 单服务 MessageTree 查询结果。
 */
@NamedInterface("trace")
@Getter
@EqualsAndHashCode
@ToString
public class MessageTreeResult {

    private final TraceTree tree;

    private final boolean expired;

    private final boolean missing;

    public MessageTreeResult(TraceTree tree, boolean expired, boolean missing) {
        this.tree = tree;
        this.expired = expired;
        this.missing = missing;
    }

    public boolean usable() {
        return Objects.nonNull(tree);
    }
}
