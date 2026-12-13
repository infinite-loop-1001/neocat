package com.neocat.client;

/**
 * 远程调用事务的便捷句柄；底层仍是 {@code TRANSACTION}（{@code category = "CALL"}）并携带下游元信息。
 *
 * <p>实现 {@link AutoCloseable}，{@link #close()} 委托 {@link #complete()} 且不抛受检异常。
 */
public final class RemoteCallHandle implements AutoCloseable {

    static final String CALL_CATEGORY = "CALL";

    private final Transaction transaction;

    RemoteCallHandle(TraceContext context, String downstreamService, String callType, String name) {
        this.transaction = new Transaction(context, CALL_CATEGORY, name, downstreamService, callType);
    }

    public void setStatus(String status) {
        transaction.setStatus(status);
    }

    /**
     * 以异常结束本次远程调用：置失败状态并记录异常堆栈；传 null 不改变状态。
     */
    public void setStatus(Throwable exception) {
        transaction.setStatus(exception);
    }

    /**
     * 记录远程调用异常；若原状态为成功则同步置为失败。
     */
    public void setException(Throwable exception) {
        transaction.setException(exception);
    }

    /**
     * 记录下游目标地址（如 {@code 10.0.0.12:8080}），对应协议 {@code RemoteCall.downstream_address}。
     */
    public void setDownstreamAddress(String downstreamAddress) {
        transaction.setDownstreamAddress(downstreamAddress);
    }

    /**
     * 附加自定义标签（写入 {@code Node.tags}）。
     */
    public void addTag(String key, String value) {
        transaction.addTag(key, value);
    }

    public void complete() {
        transaction.complete();
    }

    @Override
    public void close() {
        complete();
    }

    public String getStatus() {
        return transaction.getStatus();
    }

    public long getDuration() {
        return transaction.getDuration();
    }
}
