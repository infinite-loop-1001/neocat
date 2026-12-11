package com.neocat.client;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.neocat.protocol.ingest.v1.Kind;

/**
 * 采集期的普通消息；只有整树投递时才构造协议节点。
 */
abstract class ClientMessage {

    static final int MAX_TAGS = 32;

    static final int MAX_TAG_KEY_LENGTH = 64;

    static final int MAX_TAG_VALUE_LENGTH = 512;

    private final String nodeId;

    private final Kind kind;

    private final String category;

    private final String name;

    private final long timestamp;

    private Map<String, String> tags;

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

    void putTag(String key, String value) {
        if (Objects.isNull(key) || key.isBlank() || Objects.isNull(value)) {
            return;
        }
        String normalizedKey = truncate(key.trim(), MAX_TAG_KEY_LENGTH);
        String normalizedValue = truncate(value, MAX_TAG_VALUE_LENGTH);
        if (Objects.isNull(tags)) {
            tags = new LinkedHashMap<>();
        }
        if (!tags.containsKey(normalizedKey) && tags.size() >= MAX_TAGS) {
            return;
        }
        tags.put(normalizedKey, normalizedValue);
    }

    void putAllTags(Map<String, String> entries) {
        if (Objects.isNull(entries)) {
            return;
        }
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            putTag(entry.getKey(), entry.getValue());
        }
    }

    boolean hasTags() {
        return Objects.nonNull(tags);
    }

    Map<String, String> getTags() {
        return Objects.isNull(tags) ? new HashMap<>() : tags;
    }

    static String truncate(String value, int maxLength) {
        if (Objects.isNull(value) || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    abstract String getStatus();
}
