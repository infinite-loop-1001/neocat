package com.neocat.client;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

import com.neocat.protocol.ingest.v1.MessageTree;

/**
 * 对齐 CAT DefaultTraceContext.start/add/end：Context 持有树与事务栈，
 * Transaction 持有 Context 与子消息，栈清空后投递并重置当前树。
 * 同步保护仅用于显式 detach 后的异步完成及停机，不隐式传播到其他线程。
 */
final class TraceContext {

    private static final ThreadLocal<TraceContext> LOCAL = new ThreadLocal<>();

    // 弱引用不延长已退出线程或已释放异步句柄的树生命周期。
    private static final ActiveContextRegistry ACTIVE = new ActiveContextRegistry();

    private static final int MAX_MESSAGE_ID_LENGTH = 256;

    private final NeoCatClient client;

    private final Deque<Transaction> stack;

    private LocalMessageTree tree;

    private String traceId;

    private String callerNodeId;

    private String parentMessageId;

    private String rootMessageId;

    private String traceFlags;

    private String traceState;

    private int nodeCount;

    private TraceContext(NeoCatClient client) {
        this.client = client;
        this.stack = new ArrayDeque<>();
        this.traceId = "";
        this.callerNodeId = "";
        this.parentMessageId = "";
        this.rootMessageId = "";
        this.traceFlags = W3cTraceContext.DEFAULT_FLAGS;
        this.traceState = "";
    }

    static TraceContext current(NeoCatClient client) {
        if (Objects.isNull(client) || !client.enabled()) {
            return null;
        }
        TraceContext context = LOCAL.get();
        if (Objects.isNull(context) || !Objects.equals(context.client, client)) {
            clear();
            context = new TraceContext(client);
            LOCAL.set(context);
        }
        return context;
    }

    static TraceContext peek() {
        return LOCAL.get();
    }

    static void clear() {
        TraceContext context = LOCAL.get();
        if (Objects.nonNull(context)) {
            context.abandon();
        }
        detach();
    }

    static void detach() {
        LOCAL.remove();
    }

    /**
     * 客户端停止接收后释放其全部活动树，包括其他线程与已解绑的树。
     */
    static void abandonAll(NeoCatClient client) {
        TraceContext local = LOCAL.get();
        if (Objects.nonNull(local) && Objects.equals(local.client, client)) {
            clear();
        }
        for (TraceContext context : ACTIVE.snapshot()) {
            if (Objects.equals(context.client, client)) {
                context.abandon();
            }
        }
    }

    synchronized LocalMessageTree getMessageTree() {
        return tree;
    }

    synchronized String currentTraceId() {
        if (Objects.nonNull(tree)) {
            return tree.getTraceId();
        }
        return Objects.requireNonNullElse(traceId, "");
    }

    synchronized String currentMessageId() {
        return Objects.nonNull(tree) ? tree.getMessageId() : "";
    }

    synchronized W3cTraceContext w3cContextForInjection() {
        if (Objects.isNull(tree)) {
            return null;
        }
        String activeNodeId = currentNodeId();
        if (Objects.isNull(activeNodeId) || activeNodeId.isBlank()) {
            return null;
        }
        String outboundTraceState = W3cTraceCodec.formatTraceStateWithNeoCat(
                traceState, tree.getMessageId(), tree.getRootMessageId());
        return new W3cTraceContext(
                tree.getTraceId(), activeNodeId, traceFlags, outboundTraceState,
                tree.getMessageId(), tree.getRootMessageId());
    }

    synchronized void attachTrace(String upstreamTraceId, String upstreamCallerNodeId) {
        attachTrace(upstreamTraceId, upstreamCallerNodeId, "", "");
    }

    synchronized void attachTrace(String upstreamTraceId, String upstreamCallerNodeId,
                                  String upstreamParentMessageId, String upstreamRootMessageId) {
        String normalizedTraceId = Objects.requireNonNullElse(upstreamTraceId, "").trim();
        String normalizedCallerId = Objects.requireNonNullElse(upstreamCallerNodeId, "").trim();
        if (!TraceIds.isValidTraceId(normalizedTraceId)) {
            return;
        }
        this.traceId = normalizedTraceId;
        this.callerNodeId = TraceIds.isValidNodeId(normalizedCallerId) ? normalizedCallerId : "";
        this.parentMessageId = normalizeMessageId(upstreamParentMessageId);
        this.rootMessageId = normalizeMessageId(upstreamRootMessageId);
        this.traceFlags = W3cTraceContext.DEFAULT_FLAGS;
        this.traceState = "";
    }

    synchronized void attachW3cContext(W3cTraceContext incoming) {
        if (Objects.isNull(incoming)) {
            return;
        }
        this.traceId = incoming.getTraceId();
        this.callerNodeId = incoming.getCallerNodeId();
        this.parentMessageId = normalizeMessageId(incoming.getParentMessageId());
        this.rootMessageId = normalizeMessageId(incoming.getRootMessageId());
        this.traceFlags = incoming.getTraceFlags();
        this.traceState = incoming.getTraceState();
    }

    synchronized boolean start(Transaction transaction) {
        if (!accept(transaction)) {
            return false;
        }
        append(transaction);
        stack.push(transaction);
        return true;
    }

    synchronized void add(ClientMessage message) {
        if (!accept(message)) {
            return;
        }
        append(message);
        if (Objects.isNull(stack.peek())) {
            deliver();
        }
    }

    synchronized void end(Transaction transaction) {
        if (!stack.contains(transaction)) {
            // 已丢弃、已投递或属于旧树的句柄只能结束自身，不能回退新树的栈。
            transaction.finish();
            return;
        }
        Transaction current;
        do {
            current = stack.pop();
            if (Objects.equals(current, transaction)) {
                current.finish();
            } else {
                current.finishIncomplete();
            }
        } while (!Objects.equals(current, transaction));
        if (Objects.isNull(stack.peek())) {
            deliver();
        }
    }

    synchronized void abandon() {
        abandonWithReason(false);
    }

    private String currentNodeId() {
        Transaction active = stack.peek();
        if (Objects.nonNull(active)) {
            return active.getNodeId();
        }
        ClientMessage root = tree.getMessage();
        return Objects.nonNull(root) ? root.getNodeId() : "";
    }

    private synchronized void abandonWithReason(boolean overflow) {
        if (Objects.nonNull(tree)) {
            reset();
            if (ACTIVE.remove(this)) {
                if (overflow) {
                    client.recordTreeOverflow();
                } else {
                    client.recordAbandoned();
                }
            }
        }
    }

    private boolean accept(ClientMessage firstMessage) {
        if (!client.enabled()) {
            return false;
        }
        if (Objects.isNull(tree)) {
            String effectiveTraceId = TraceIds.isValidTraceId(traceId) ? traceId : TraceIds.newTraceId();
            String messageId = effectiveTraceId + "-" + firstMessage.getNodeId();
            boolean entryTree = callerNodeId.isBlank() && parentMessageId.isBlank();
            String effectiveRootMessageId;
            if (entryTree) {
                effectiveRootMessageId = messageId;
            } else if (!rootMessageId.isBlank()) {
                effectiveRootMessageId = rootMessageId;
            } else {
                effectiveRootMessageId = "";
            }
            tree = new LocalMessageTree(client.serviceName(), client.instanceId(),
                    effectiveTraceId, messageId, effectiveRootMessageId, parentMessageId, callerNodeId);
            ACTIVE.add(this);
            // 注册与停机可能并发；停机遍历没看见的 Context 不再接受消息。
            if (!client.enabled()) {
                reset();
                ACTIVE.remove(this);
                return false;
            }
        }
        if (nodeCount >= client.maxNodesPerTree()) {
            abandonWithReason(true);
            return false;
        }
        nodeCount++;
        return true;
    }

    private void append(ClientMessage message) {
        Transaction parent = stack.peek();
        if (Objects.isNull(parent)) {
            tree.setMessage(message);
        } else {
            parent.getChildren().add(message);
        }
    }

    private void deliver() {
        MessageTree snapshot;
        try {
            snapshot = tree.toProtocol();
        } finally {
            reset();
            ACTIVE.remove(this);
        }
        client.offer(snapshot);
    }

    private void reset() {
        tree.reset();
        tree = null;
        stack.clear();
        nodeCount = 0;
    }

    private static String normalizeMessageId(String value) {
        if (Objects.isNull(value)) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() || trimmed.length() > MAX_MESSAGE_ID_LENGTH ? "" : trimmed;
    }
}
