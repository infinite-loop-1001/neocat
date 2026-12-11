package com.neocat.client;

import java.util.Objects;

import com.neocat.protocol.ingest.v1.Status;

/**
 * 服务端返回非 2xx 时携带结构化回执的异常。
 *
 * <p>继承 {@link IllegalStateException} 以保持既有 {@link HttpMessageSender} 异常契约。
 */
final class IngestSendException extends IllegalStateException {

    private final int httpStatus;

    private final Status status;

    private final String code;

    private final String summary;

    IngestSendException(int httpStatus, Status status, String code, String summary) {
        super(summary);
        this.httpStatus = httpStatus;
        this.status = Objects.isNull(status) ? Status.STATUS_UNSPECIFIED : status;
        this.code = Objects.requireNonNullElse(code, "");
        this.summary = Objects.requireNonNullElse(summary, "");
    }

    int getHttpStatus() {
        return httpStatus;
    }

    Status getStatus() {
        return status;
    }

    String getCode() {
        return code;
    }

    String getSummary() {
        return summary;
    }
}
