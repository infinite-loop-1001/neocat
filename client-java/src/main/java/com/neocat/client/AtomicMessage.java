package com.neocat.client;

import java.util.Map;
import java.util.Objects;

import com.google.common.collect.Maps;
import com.neocat.protocol.ingest.v1.Kind;

/**
 * 没有事务范围的 Event、Metric 与 Heartbeat。输入在打点时复制。
 */
final class AtomicMessage extends ClientMessage {

    private final String status;

    private final double value;

    private final Map<String, String> values;

    private AtomicMessage(Kind kind, String category, String name, String status,
                          double value, Map<String, String> values) {
        super(kind, category, name);
        this.status = status;
        this.value = value;
        this.values = Objects.isNull(values) ? Maps.newHashMap() : Maps.newHashMap(values);
    }

    static AtomicMessage event(String category, String name, String status) {
        return new AtomicMessage(Kind.EVENT, category, name, status, 0, null);
    }

    static AtomicMessage metric(String name, double value, Map<String, String> labels) {
        return new AtomicMessage(Kind.METRIC, name, name, Transaction.SUCCESS, value, labels);
    }

    static AtomicMessage heartbeat(Map<String, String> values) {
        return new AtomicMessage(Kind.HEARTBEAT, "jvm", "jvm", Transaction.SUCCESS, 0, values);
    }

    @Override
    String getStatus() {
        return status;
    }

    double getValue() {
        return value;
    }

    Map<String, String> getValues() {
        return values;
    }
}
