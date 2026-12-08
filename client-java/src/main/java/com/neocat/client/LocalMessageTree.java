package com.neocat.client;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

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

    private final String service;

    private final String instance;

    private final String messageId;

    private final String rootMessageId;

    private final String parentMessageId;

    private ClientMessage message;

    LocalMessageTree(String service, String instance, String messageId, String root, String parent) {
        this.service = Objects.requireNonNull(service);
        this.instance = Objects.requireNonNull(instance);
        this.messageId = Objects.requireNonNull(messageId);
        this.rootMessageId = root.isBlank() ? messageId : root;
        this.parentMessageId = Objects.requireNonNull(parent);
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
                .setMessageId(messageId).setRootMessageId(rootMessageId).setParentMessageId(parentMessageId);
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
        if (message instanceof Transaction transaction) {
            node.setDurationMs(transaction.getDuration());
            Throwable exception = transaction.getException();
            if (Objects.nonNull(exception)) {
                StringBuilder stack = new StringBuilder();
                for (StackTraceElement element : exception.getStackTrace()) {
                    stack.append("\tat ").append(element).append('\n');
                }
                node.setException(ExceptionInfo.newBuilder().setExceptionName(exception.getClass().getName())
                        .setExceptionMessage(Objects.requireNonNullElse(exception.getMessage(), ""))
                        .setStackTrace(stack.toString()).build());
            }
            if (Objects.equals(message.getKind(), Kind.REMOTE_CALL)) {
                node.setRemoteCall(RemoteCall.newBuilder()
                        .setDownstreamService(transaction.getDownstreamService())
                        .setCallType(Objects.requireNonNullElse(transaction.getType(), ""))
                        .setStatus(node.getStatus()).build());
            }
            if (transaction.isIncomplete()) {
                node.putTags("neocat.incomplete", "true");
            }
        } else if (message instanceof AtomicMessage atomic) {
            if (Objects.equals(message.getKind(), Kind.METRIC)) {
                node.setMetric(MetricValue.newBuilder().setName(node.getName())
                        .setValue(atomic.getValue()).putAllLabels(atomic.getValues()).build());
            } else if (Objects.equals(message.getKind(), Kind.HEARTBEAT)) {
                node.setHeartbeat(JvmHeartbeatSampler.payload(atomic.getValues()));
            }
        }
        return node.build();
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
