package com.neocat.client;

import com.neocat.protocol.ingest.v1.Kind;

/**
 * 远程调用的返回句柄；与本地 Transaction 共用 Context 生命周期。
 */
public final class RemoteCallHandle {

    private final Transaction transaction;

    RemoteCallHandle(TraceContext context, String downstreamService, String callType, String name) {
        this.transaction = new Transaction(context, Kind.REMOTE_CALL, callType, name, downstreamService);
    }

    public void setStatus(String status) {
        transaction.setStatus(status);
    }

    public void complete() {
        transaction.complete();
    }

    public long getDuration() {
        return transaction.getDuration();
    }
}
