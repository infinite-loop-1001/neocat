package com.neocat.trace.domain.tree;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import com.neocat.trace.domain.tree.result.MessageTreeResult;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;

/**
 * 单服务独立 MessageTree 查询（监控指标抽检入口）。
 *
 * <p>只读取指定 {@code messageId} 对应的单棵本地树，不拉取同链路其他服务树、不做跨服务合并。
 */
@NamedInterface("trace")
@Service
public class MessageTreeQueryService {

    private final RawTreeStore store;

    public MessageTreeQueryService(RawTreeStore store) {
        this.store = store;
    }

    public MessageTreeResult find(String messageId, Instant now, Duration retention) {
        TraceTree tree = store.findByMessageId(messageId);
        if (Objects.isNull(tree)) {
            return store.everExisted(messageId)
                    ? new MessageTreeResult(null, true, false)
                    : new MessageTreeResult(null, false, true);
        }
        Instant at = Instant.ofEpochMilli(tree.getTreeTimestamp());
        if (at.isBefore(now.minus(retention))) {
            return new MessageTreeResult(null, true, false);
        }
        return new MessageTreeResult(tree, false, false);
    }
}
