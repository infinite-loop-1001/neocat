package com.neocat.client;

import java.util.Objects;

/**
 * 从 W3C Trace Context 传播边界解析出的上游上下文。
 * 仅用于网络边界与 {@link TraceContext} 衔接，不向内部领域暴露 Span 概念。
 */
final class W3cTraceContext {

    static final String DEFAULT_FLAGS = "01";

    private final String traceId;

    private final String callerNodeId;

    private final String traceFlags;

    private final String traceState;

    private final String parentMessageId;

    private final String rootMessageId;

    W3cTraceContext(String traceId, String callerNodeId, String traceFlags, String traceState) {
        this(traceId, callerNodeId, traceFlags, traceState, "", "");
    }

    W3cTraceContext(String traceId, String callerNodeId, String traceFlags, String traceState,
                    String parentMessageId, String rootMessageId) {
        this.traceId = Objects.requireNonNull(traceId);
        this.callerNodeId = Objects.requireNonNull(callerNodeId);
        this.traceFlags = Objects.isNull(traceFlags) || traceFlags.isBlank() ? DEFAULT_FLAGS : traceFlags;
        this.traceState = Objects.requireNonNullElse(traceState, "");
        this.parentMessageId = Objects.requireNonNullElse(parentMessageId, "");
        this.rootMessageId = Objects.requireNonNullElse(rootMessageId, "");
    }

    String getTraceId() {
        return traceId;
    }

    String getCallerNodeId() {
        return callerNodeId;
    }

    String getTraceFlags() {
        return traceFlags;
    }

    String getTraceState() {
        return traceState;
    }

    String getParentMessageId() {
        return parentMessageId;
    }

    String getRootMessageId() {
        return rootMessageId;
    }
}
