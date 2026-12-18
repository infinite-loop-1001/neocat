package com.neocat.client;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import com.neocat.protocol.ingest.v1.ExceptionInfo;
import com.neocat.protocol.ingest.v1.Kind;
import com.neocat.protocol.ingest.v1.MessageTree;
import com.neocat.protocol.ingest.v1.MetricValue;
import com.neocat.protocol.ingest.v1.Node;
import com.neocat.protocol.ingest.v1.RemoteCall;

/**
 * 对应 CAT MessageTree：只保存元信息与根消息，不管理事务栈或完成状态。
 */
final class LocalMessageTree {

    static final int MAX_CAUSE_DEPTH = 5;

    static final int MAX_STACK_TRACE_CHARS = 8192;

    static final int MAX_EXCEPTION_MESSAGE_CHARS = 1024;

    private static final String TRUNCATED_SUFFIX = "\n... (truncated)";

    private final String service;

    private final String instance;

    private final String traceId;

    private final String messageId;

    private final String rootMessageId;

    private final String parentMessageId;

    private final String callerNodeId;

    private ClientMessage message;

    LocalMessageTree(String service, String instance, String traceId, String messageId,
                     String rootMessageId, String callerNodeId) {
        this(service, instance, traceId, messageId, rootMessageId, "", callerNodeId);
    }

    LocalMessageTree(String service, String instance, String traceId, String messageId,
                     String rootMessageId, String parentMessageId, String callerNodeId) {
        this.service = Objects.requireNonNull(service);
        this.instance = Objects.requireNonNull(instance);
        this.traceId = Objects.requireNonNull(traceId);
        this.messageId = Objects.requireNonNull(messageId);
        this.rootMessageId = Objects.requireNonNullElse(rootMessageId, "");
        this.parentMessageId = Objects.requireNonNullElse(parentMessageId, "");
        this.callerNodeId = Objects.requireNonNullElse(callerNodeId, "");
    }

    String getTraceId() {
        return traceId;
    }

    String getMessageId() {
        return messageId;
    }

    String getRootMessageId() {
        return rootMessageId;
    }

    String getParentMessageId() {
        return parentMessageId;
    }

    String getCallerNodeId() {
        return callerNodeId;
    }

    ClientMessage getMessage() {
        return message;
    }

    void setMessage(ClientMessage message) {
        this.message = message;
    }

    /**
     * 非递归前序展开，保持创建顺序；Builder 只存在于本次投递中。
     */
    MessageTree toProtocol() {
        MessageTree.Builder tree = MessageTree.newBuilder().setServiceName(service).setInstanceId(instance)
                .setTraceId(traceId).setMessageId(messageId)
                .setRootMessageId(rootMessageId).setParentMessageId(parentMessageId)
                .setCallerNodeId(callerNodeId);
        Deque<ClientMessage> pendingMessages = new ArrayDeque<>();
        Deque<String> pendingParentNodeIds = new ArrayDeque<>();
        pendingMessages.push(Objects.requireNonNull(message));
        pendingParentNodeIds.push("");
        long timestamp = Long.MAX_VALUE;
        ClientMessage current;
        while (Objects.nonNull(current = pendingMessages.poll())) {
            String parentNodeId = pendingParentNodeIds.poll();
            Node node = toNode(current, parentNodeId);
            tree.addNodes(node);
            timestamp = Math.min(timestamp, node.getTimestamp());
            if (current instanceof Transaction transaction) {
                List<ClientMessage> children = transaction.getChildren();
                for (int i = children.size() - 1; i >= 0; i--) {
                    pendingMessages.push(children.get(i));
                    pendingParentNodeIds.push(node.getNodeId());
                }
            }
        }
        return tree.setTreeTimestamp(timestamp).build();
    }

    /**
     * Builder 在本方法内创建并完成，不向消息对象或其他方法传递。
     */
    private Node toNode(ClientMessage message, String parentNodeId) {
        Node.Builder node = Node.newBuilder().setNodeId(message.getNodeId()).setKind(message.getKind())
                .setCategory(Objects.requireNonNullElse(message.category(), ""))
                .setName(Objects.requireNonNullElse(message.name(), ""))
                .setStatus(Objects.requireNonNullElse(message.getStatus(), Transaction.SUCCESS))
                .setTimestamp(message.getTimestamp()).setParentNodeId(parentNodeId);
        if (message.hasTags()) {
            node.putAllTags(message.getTags());
        }
        if (message instanceof Transaction transaction) {
            node.setDurationMs(transaction.getDuration());
            Throwable exception = transaction.getException();
            if (Objects.nonNull(exception)) {
                node.setException(buildExceptionInfo(exception));
            }
            if (transaction.hasDownstream()) {
                node.setRemoteCall(RemoteCall.newBuilder()
                        .setDownstreamService(transaction.getDownstreamService())
                        .setDownstreamAddress(transaction.getDownstreamAddress())
                        .setCallType(Objects.requireNonNullElse(transaction.getCallType(), ""))
                        .setStatus(node.getStatus()).build());
            }
            if (transaction.isIncomplete()) {
                node.putTags("neocat.incomplete", "true");
            }
        } else if (message instanceof AtomicMessage atomic) {
            Throwable exception = atomic.getException();
            if (Objects.nonNull(exception)) {
                node.setException(buildExceptionInfo(exception));
            }
            if (Objects.equals(message.getKind(), Kind.METRIC)) {
                node.setMetric(MetricValue.newBuilder().setName(node.getName())
                        .setValue(atomic.getValue()).putAllLabels(atomic.getValues()).build());
            } else if (Objects.equals(message.getKind(), Kind.HEARTBEAT)) {
                node.setHeartbeat(JvmHeartbeatSampler.payload(atomic.getValues()));
            }
        }
        return node.build();
    }

    private static ExceptionInfo buildExceptionInfo(Throwable root) {
        String message = ClientMessage.truncate(
                Objects.requireNonNullElse(root.getMessage(), ""), MAX_EXCEPTION_MESSAGE_CHARS);
        return ExceptionInfo.newBuilder()
                .setExceptionName(root.getClass().getName())
                .setExceptionMessage(message)
                .setStackTrace(formatStackTrace(root))
                .build();
    }

    private static String formatStackTrace(Throwable root) {
        StringBuilder stack = new StringBuilder();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = root;
        int depth = 0;
        boolean truncated = false;
        while (Objects.nonNull(current) && visited.add(current)) {
            if (depth > 0) {
                if (!appendWithinLimit(stack, "Caused by: " + current.getClass().getName()
                        + formatMessageSuffix(current) + '\n')) {
                    truncated = true;
                    break;
                }
            }
            for (StackTraceElement element : current.getStackTrace()) {
                if (!appendWithinLimit(stack, "\tat " + element + '\n')) {
                    truncated = true;
                    break;
                }
            }
            if (truncated) {
                break;
            }
            Throwable next = current.getCause();
            if (Objects.nonNull(next) && depth >= MAX_CAUSE_DEPTH) {
                appendWithinLimit(stack, "... (cause depth limit reached)\n");
                break;
            }
            current = next;
            depth++;
        }
        if (truncated) {
            stack.append(TRUNCATED_SUFFIX);
        }
        return stack.toString();
    }

    private static String formatMessageSuffix(Throwable error) {
        String message = error.getMessage();
        if (Objects.isNull(message) || message.isBlank()) {
            return "";
        }
        return ": " + ClientMessage.truncate(message, MAX_EXCEPTION_MESSAGE_CHARS);
    }

    private static boolean appendWithinLimit(StringBuilder builder, String line) {
        int remaining = MAX_STACK_TRACE_CHARS - builder.length();
        if (remaining <= 0) {
            return false;
        }
        if (line.length() <= remaining) {
            builder.append(line);
            return true;
        }
        builder.append(line, 0, remaining);
        return false;
    }

    /**
     * 释放普通消息间的子引用，避免迟到句柄保留整棵已投递或已丢弃的树。
     */
    void reset() {
        Deque<ClientMessage> pending = new ArrayDeque<>();
        if (Objects.nonNull(message)) {
            pending.push(message);
        }
        ClientMessage current;
        while (Objects.nonNull(current = pending.poll())) {
            if (current instanceof Transaction transaction) {
                pending.addAll(transaction.getChildren());
                transaction.getChildren().clear();
            }
        }
        message = null;
    }

}
