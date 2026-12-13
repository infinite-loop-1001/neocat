package com.neocat.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import com.neocat.protocol.ingest.v1.Kind;

/**
 * 一次本地事务记录（对应协议 TRANSACTION 节点）。
 *
 * <p>语义对应 PRD 02 §3 与 PRD 03 §7：耗时参与分位；非成功状态派生 Problem 异常类；
 * URL/SQL/CALL/CACHE 超过平台阈值还会派生慢类。
 *
 * <p>实现 {@link AutoCloseable}，{@link #close()} 委托 {@link #complete()} 且不抛受检异常，
 * 可直接用于 {@code try-with-resources}。**记录过程永不向业务抛异常**。
 */
public class Transaction extends ClientMessage implements AutoCloseable {

    /**
     * 成功状态常量，与协议约定一致。
     */
    public static final String SUCCESS = "0";

    /**
     * 失败状态常量。
     */
    public static final String FAILURE = "ERROR";

    private final TraceContext context;

    private final List<ClientMessage> children;

    private final String downstreamService;

    private final String callType;

    private final long start;

    private String downstreamAddress;

    private String status;

    private Throwable exception;

    private long explicitDuration;

    private long duration;

    private boolean completed;

    private boolean incomplete;

    Transaction(TraceContext context, String type, String name) {
        this(context, type, name, "", "");
    }

    Transaction(TraceContext context, String category, String name, String downstreamService, String callType) {
        super(Kind.TRANSACTION, category, name);
        this.children = new ArrayList<>();
        this.downstreamService = Objects.requireNonNullElse(downstreamService, "");
        this.callType = Objects.requireNonNullElse(callType, "");
        this.downstreamAddress = "";
        this.start = System.nanoTime();
        this.status = SUCCESS;
        this.explicitDuration = -1L;
        TraceContext started = null;
        try {
            if (Objects.nonNull(context) && context.start(this)) {
                started = context;
            }
        } catch (RuntimeException ignored) {
            // 配置读取或记录构造失败不影响业务，句柄降级为 no-op。
        }
        this.context = started;
    }

    public void setStatus(String status) {
        if (!completed) {
            this.status = status;
        }
    }

    /**
     * 以异常结束本次记录：置失败状态并记录异常（技术设计 04 §8.2 的 catch 分支）。
     *
     * <p>等价于先 {@code setStatus(FAILURE)} 再 {@link #setException(Throwable)}；
     * 传 null 视为不改变状态，避免把成功的调用记录成失败。
     */
    public void setStatus(Throwable exception) {
        if (completed || Objects.isNull(exception)) {
            return;
        }
        this.exception = exception;
        this.status = FAILURE;
    }

    /**
     * 记录异常：异常名成为 Problem 的聚合键（PRD 03 §9）。
     */
    public void setException(Throwable exception) {
        if (completed) {
            return;
        }
        this.exception = exception;
        if (Objects.isNull(this.status) || Objects.equals(SUCCESS, this.status)) {
            this.status = FAILURE;
        }
    }

    /**
     * 附加自定义标签（写入 {@code Node.tags}）；内置键数与值长度保护，避免大文本撑爆单树。
     */
    public void addTag(String key, String value) {
        if (!completed) {
            putTag(key, value);
        }
    }

    /**
     * 显式指定事务耗时（毫秒），沿用 CAT {@code setDurationInMillis} 语义。
     *
     * <p>适用于非当前线程实测耗时的指标型事务（如 MQ 端到端消费延迟）；
     * 未调用时 {@link #complete()} 按单调时钟自动计时。负值钳位到 0。
     */
    public void setDurationInMillis(long durationMs) {
        if (!completed) {
            this.explicitDuration = Math.max(0L, durationMs);
        }
    }

    /**
     * 完成当前范围；子事务仅退栈，顶层事务结束才将整棵树入队。重复调用无效。
     */
    public void complete() {
        if (completed) {
            return;
        }
        try {
            if (Objects.nonNull(context)) {
                context.end(this);
            } else {
                finish();
            }
        } catch (Throwable ignored) {
            // 记录失败绝不影响业务
        }
    }

    @Override
    public void close() {
        complete();
    }

    public String getType() {
        return category();
    }

    public String getName() {
        return name();
    }

    @Override
    public String getStatus() {
        return status;
    }

    public long getDuration() {
        return duration;
    }

    public boolean isCompleted() {
        return completed;
    }

    List<ClientMessage> getChildren() {
        return children;
    }

    void finish() {
        if (!completed) {
            duration = explicitDuration >= 0L
                    ? explicitDuration
                    : Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            completed = true;
        }
    }

    void finishIncomplete() {
        status = "INCOMPLETE";
        incomplete = true;
        finish();
    }

    Throwable getException() {
        return exception;
    }

    String getDownstreamService() {
        return downstreamService;
    }

    boolean hasDownstream() {
        return !downstreamService.isBlank();
    }

    String getCallType() {
        return callType.isBlank() ? getType() : callType;
    }

    void setDownstreamAddress(String address) {
        if (!completed) {
            this.downstreamAddress = Objects.isNull(address) ? "" : address.trim();
        }
    }

    String getDownstreamAddress() {
        return downstreamAddress;
    }

    boolean isIncomplete() {
        return incomplete;
    }
}
