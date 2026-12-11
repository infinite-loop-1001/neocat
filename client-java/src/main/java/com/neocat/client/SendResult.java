package com.neocat.client;

import java.util.Objects;

import com.neocat.protocol.ingest.v1.Status;

/**
 * 一次批次发送的回执摘要，仅在 SDK 内部用于自观测统计与限流告警。
 */
final class SendResult {

    private final int httpStatus;

    private final Status status;

    private final String code;

    private final int acceptedTrees;

    private final int duplicateTrees;

    private final int droppedTrees;

    private final int rejectedTrees;

    private final String message;

    SendResult(int httpStatus, Status status, String code,
               int acceptedTrees, int duplicateTrees, int droppedTrees,
               int rejectedTrees, String message) {
        this.httpStatus = httpStatus;
        this.status = Objects.isNull(status) ? Status.STATUS_UNSPECIFIED : status;
        this.code = Objects.requireNonNullElse(code, "");
        this.acceptedTrees = Math.max(0, acceptedTrees);
        this.duplicateTrees = Math.max(0, duplicateTrees);
        this.droppedTrees = Math.max(0, droppedTrees);
        this.rejectedTrees = Math.max(0, rejectedTrees);
        this.message = Objects.requireNonNullElse(message, "");
    }

    static SendResult accepted(int httpStatus) {
        return new SendResult(httpStatus, Status.ACCEPTED, "OK", 0, 0, 0, 0, "");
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

    int getAcceptedTrees() {
        return acceptedTrees;
    }

    int getDuplicateTrees() {
        return duplicateTrees;
    }

    int getDroppedTrees() {
        return droppedTrees;
    }

    int getRejectedTrees() {
        return rejectedTrees;
    }

    String getMessage() {
        return message;
    }
}
