package com.neocat.client;

import java.util.UUID;

import com.neocat.protocol.ingest.v1.Kind;

/**
 * 采集期的普通消息；只有整树投递时才构造协议节点。
 */
abstract class ClientMessage {

    private final String nodeId;

    private final Kind kind;

    private final String category;

    private final String name;

    private final long timestamp;

    ClientMessage(Kind kind, String category, String name) {
        this.nodeId = UUID.randomUUID().toString();
        this.kind = kind;
        this.category = category;
        this.name = name;
        this.timestamp = System.currentTimeMillis();
    }

    String category() {
        return category;
    }

    String name() {
        return name;
    }

    String getNodeId() {
        return nodeId;
    }

    Kind getKind() {
        return kind;
    }

    long getTimestamp() {
        return timestamp;
    }

    abstract String getStatus();
}
