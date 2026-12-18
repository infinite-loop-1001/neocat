package com.neocat.client;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * NeoCat 的 Cat 风格静态 SDK 入口。
 *
 * <p>首次记录时从系统属性和环境变量懒初始化。缺少 endpoint 或 service name
 * 时降级为空实现，不影响业务线程。一个 JVM 只维护一个客户端实例；显式 {@link #init}
 * 主要用于测试和需要自定义 {@link MessageSender} 的嵌入场景。
 */
public final class NeoCat {

    private static final Logger LOGGER = Logger.getLogger(NeoCat.class.getName());

    private static final int MAX_HEADER_LENGTH = 4096;

    private static final Object INIT_LOCK = new Object();

    private static volatile NeoCatClient core;

    private static volatile boolean initialized;

    private NeoCat() {
    }

    /**
     * 显式按系统属性/环境变量初始化；通常不需要调用，首次记录会自动初始化。
     */
    public static void init() {
        synchronized (INIT_LOCK) {
            replace(createFromEnvironment());
            initialized = true;
        }
    }

    /**
     * 显式安装配置和发送器。用于测试、代理传输和其他需要自定义发送器的嵌入场景。
     * 重复初始化会切换客户端，并在配置超时内尽力关闭旧客户端。
     */
    public static void init(ClientConfig config, MessageSender sender) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(sender, "sender");
        synchronized (INIT_LOCK) {
            replace(createCore(config, sender, config.serviceName(), config.instanceId()));
            initialized = true;
        }
    }

    /**
     * 显式覆盖服务和实例标识，其余运行参数取自 {@link ClientConfig}。
     */
    public static void init(ClientConfig config, String serviceName, String instanceId, MessageSender sender) {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(sender, "sender");
        synchronized (INIT_LOCK) {
            replace(createCore(config, sender, serviceName, instanceId));
            initialized = true;
        }
    }

    /**
     * 按配置自建 HTTP 发送器；配置必须包含 endpoint、serviceName 和 instanceId。
     */
    public static void init(ClientConfig config) {
        Objects.requireNonNull(config, "config");
        String endpoint = requireText(config.endpoint(), "endpoint");
        init(config, HttpMessageSender.of(config, endpoint));
    }

    public static Transaction newTransaction(String type, String name) {
        return new Transaction(currentContext(), type, name);
    }

    public static RemoteCallHandle newRemoteCall(String downstreamService, String callType, String name) {
        return new RemoteCallHandle(currentContext(), downstreamService, callType, name);
    }

    public static void logEvent(String category, String name, String status) {
        logEvent(category, name, status, null);
    }

    public static void logEvent(String category, String name, String status, Map<String, String> tags) {
        try {
            add(AtomicMessage.event(category, name, status, tags));
        } catch (RuntimeException ignored) {
            // 监控记录失败不影响业务。
        }
    }

    /**
     * 记录带异常的失败事件（{@code EVENT}，状态为 {@code ERROR}，自动参与 Problem 异常聚合）。
     */
    public static void logError(String category, String name, Throwable error) {
        logError(category, name, error, null);
    }

    /**
     * 记录带异常与附加标签的失败事件。
     */
    public static void logError(String category, String name, Throwable error, Map<String, String> tags) {
        try {
            add(AtomicMessage.errorEvent(category, name, error, tags));
        } catch (RuntimeException ignored) {
            // 监控记录失败不影响业务。
        }
    }

    /**
     * 记录无 {@link Throwable} 对象的错误事件（例如纯文本 {@code log.error(msg)}）。
     *
     * <p>非空 {@code message} 会放入 {@code tags["error.message"]}（不覆盖调用方已设置的同名标签），
     * 避免把动态错误文本放进节点 {@code name} 造成高基数。
     */
    public static void logError(String category, String name, String message, Map<String, String> tags) {
        try {
            Map<String, String> merged = new LinkedHashMap<>();
            if (Objects.nonNull(tags)) {
                merged.putAll(tags);
            }
            if (Objects.nonNull(message) && !message.isBlank() && !merged.containsKey("error.message")) {
                merged.put("error.message", message);
            }
            add(AtomicMessage.errorEvent(category, name, null, merged));
        } catch (RuntimeException ignored) {
            // 监控记录失败不影响业务。
        }
    }

    public static void logMetric(String name, double value, Map<String, String> labels) {
        try {
            add(AtomicMessage.metric(name, value, labels));
        } catch (RuntimeException ignored) {
            // 监控记录失败不影响业务。
        }
    }

    public static void logHeartbeat(Map<String, String> tags) {
        try {
            add(AtomicMessage.heartbeat(tags));
        } catch (RuntimeException ignored) {
            // 监控记录失败不影响业务。
        }
    }

    /**
     * 显式采样 JVM 指标；SDK 不自行安装定时器。
     */
    public static void logJvmHeartbeat() {
        try {
            NeoCatClient value = current();
            if (Objects.nonNull(value) && value.enabled()) {
                logHeartbeat(JvmHeartbeatSampler.sample());
            }
        } catch (RuntimeException ignored) {
            // Monitoring must not break the business call.
        }
    }

    /**
     * 为当前线程的后续记录设置 W3C Trace 关联（32 位小写 hex {@code traceId} 与 16 位小写 hex {@code callerNodeId}）。
     */
    public static void attachTrace(String traceId, String callerNodeId) {
        attachTrace(traceId, callerNodeId, "", "");
    }

    /**
     * 为当前线程的后续记录设置跨服务 Trace 关联，并记录直接来源的 {@code parentMessageId}。
     */
    public static void attachTrace(String traceId, String callerNodeId, String parentMessageId) {
        attachTrace(traceId, callerNodeId, parentMessageId, "");
    }

    /**
     * 为当前线程的后续记录设置跨服务 Trace 关联，同时记录直接来源 {@code parentMessageId} 与入口 {@code rootMessageId}。
     */
    public static void attachTrace(String traceId, String callerNodeId,
                                   String parentMessageId, String rootMessageId) {
        TraceContext value = currentContext();
        if (Objects.nonNull(value)) {
            value.attachTrace(traceId, callerNodeId, parentMessageId, rootMessageId);
        }
    }

    /**
     * 将当前活动事务节点与当前 {@code MessageTree} 标识以 W3C Trace Context（{@code traceparent} + {@code tracestate}）写入出站载体。
     *
     * <p>{@code tracestate} 头部写入 {@code neocat=p:<messageId>[;r:<rootMessageId>]}，供下游记录直接来源 {@code parentMessageId}
     * 与入口 {@code rootMessageId}，同时保序透传其他厂商条目。
     * 时序约束：出站调用前须先创建当前调用对应的 {@link Transaction}（或 {@link RemoteCallHandle}），
     * 再调用本方法注入，使下游的 {@code callerNodeId} 精准指向本次出站调用节点。
     * 当前线程无活动树或 {@code setter} 为空时安全忽略。
     */
    public static void injectTrace(BiConsumer<String, String> setter) {
        if (Objects.isNull(setter)) {
            return;
        }
        try {
            TraceContext context = TraceContext.peek();
            if (Objects.isNull(context)) {
                return;
            }
            W3cTraceContext w3c = context.w3cContextForInjection();
            if (Objects.isNull(w3c)) {
                return;
            }
            String traceparent = W3cTraceCodec.formatTraceparent(
                    w3c.getTraceId(), w3c.getCallerNodeId(), w3c.getTraceFlags());
            if (traceparent.isEmpty()) {
                return;
            }
            setter.accept(TraceHeaders.TRACEPARENT, traceparent);
            if (!w3c.getTraceState().isEmpty()) {
                setter.accept(TraceHeaders.TRACESTATE, w3c.getTraceState());
            }
        } catch (Throwable ignored) {
            // 传播注入失败不影响业务调用。
        }
    }

    /**
     * 从入站载体提取 W3C Trace Context（{@code traceparent} 与可选 {@code tracestate}）并绑定到当前线程。
     *
     * <p>若 {@code tracestate} 含 NeoCat 厂商项（{@code neocat=p:<parentMessageId>[;r:<rootMessageId>]}），
     * 一并提取绑定为当前树的来源 {@code parentMessageId} 与入口 {@code rootMessageId}。
     * 时序约束：须在创建根 {@link Transaction} 之前调用。
     * {@code traceparent} 缺失或非法时整体忽略（同时不保留旧的 {@code tracestate}），开启全新链路。
     */
    public static void extractTrace(Function<String, String> getter) {
        if (Objects.isNull(getter)) {
            return;
        }
        try {
            String traceparent = readHeader(getter, TraceHeaders.TRACEPARENT);
            if (traceparent.isEmpty()) {
                return;
            }
            String tracestate = readHeader(getter, TraceHeaders.TRACESTATE);
            W3cTraceContext parsed = W3cTraceCodec.parse(traceparent, tracestate);
            if (Objects.isNull(parsed)) {
                return;
            }
            TraceContext context = currentContext();
            if (Objects.nonNull(context)) {
                context.attachW3cContext(parsed);
            }
        } catch (Throwable ignored) {
            // 传播提取失败不影响业务调用。
        }
    }

    /**
     * 返回当前线程关联的 W3C 32 位十六进制 {@code traceId}（用于业务日志 MDC 关联）；无活动树或未绑定时返回空串。
     *
     * <p>本方法只读线程上下文，不触发 SDK 懒初始化。
     */
    public static String currentTraceId() {
        try {
            TraceContext context = TraceContext.peek();
            if (Objects.isNull(context)) {
                return "";
            }
            return context.currentTraceId();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 返回当前线程活动 {@code MessageTree} 的全局唯一 {@code messageId}（用于单服务日志关联或人工定位）；无活动树时返回空串。
     *
     * <p>本方法只读线程上下文，不触发 SDK 懒初始化。
     */
    public static String currentMessageId() {
        try {
            TraceContext context = TraceContext.peek();
            if (Objects.isNull(context)) {
                return "";
            }
            return context.currentMessageId();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 清除当前线程的 Trace 关联及本地事务栈；未完成的整树丢弃并计数，避免线程池复用污染。
     */
    public static void clearTrace() {
        TraceContext.clear();
    }

    /**
     * 异步移交时仅解除当前线程绑定；既有句柄仍可完成原树，不自动传播到工作线程。
     */
    public static void detachTrace() {
        TraceContext.detach();
    }

    public static long dropped() {
        NeoCatClient current = current();
        return Objects.isNull(current) ? 0L : current.dropped();
    }

    public static int sentBatches() {
        NeoCatClient current = current();
        return Objects.isNull(current) ? 0 : current.sentBatches();
    }

    /**
     * 返回当前客户端的无锁自观测只读快照；未初始化或降级时返回全零快照。
     */
    public static NeoCatStats stats() {
        NeoCatClient current = current();
        return Objects.isNull(current) ? NeoCatStats.empty() : current.stats();
    }

    public static boolean enabled() {
        NeoCatClient current = current();
        return Objects.nonNull(current) && current.enabled();
    }

    /**
     * 等待已经入队的完整树发送，不会替业务结束仍然活动的根事务。
     */
    public static boolean awaitFlush(long timeoutMillis) {
        NeoCatClient current = current();
        return Objects.isNull(current) || current.awaitFlush(timeoutMillis);
    }

    public static void shutdown() {
        NeoCatClient current;
        synchronized (INIT_LOCK) {
            initialized = true;
            current = core;
        }
        if (Objects.nonNull(current)) {
            current.shutdown();
            TraceContext.abandonAll(current);
        }
    }

    public static void shutdown(long timeoutMillis) {
        NeoCatClient current;
        synchronized (INIT_LOCK) {
            initialized = true;
            current = core;
        }
        if (Objects.nonNull(current)) {
            current.shutdown(timeoutMillis);
            TraceContext.abandonAll(current);
        }
    }

    private static void add(ClientMessage message) {
        TraceContext context = currentContext();
        if (Objects.nonNull(context)) {
            context.add(message);
        }
    }

    private static TraceContext currentContext() {
        try {
            return TraceContext.current(current());
        } catch (RuntimeException ignored) {
            // Context 创建失败时句柄降级为 no-op，不影响业务线程。
            return null;
        }
    }

    private static NeoCatClient current() {
        if (!initialized) {
            synchronized (INIT_LOCK) {
                if (!initialized) {
                    core = createFromEnvironment();
                    initialized = true;
                }
            }
        }
        return core;
    }

    private static void replace(NeoCatClient replacement) {
        NeoCatClient previous = core;
        core = replacement;
        if (Objects.nonNull(previous)) {
            previous.shutdown();
            TraceContext.abandonAll(previous);
        }
    }

    private static NeoCatClient createFromEnvironment() {
        try {
            ClientConfig config = ClientEnvironment.load();
            if (config.endpoint().isBlank() || config.serviceName().isBlank()) {
                LOGGER.warning("NeoCat 未配置 endpoint 或 service name，SDK 降级为 no-op");
                return null;
            }
            return createCore(config, HttpMessageSender.of(config, config.endpoint()),
                    config.serviceName(), config.instanceId());
        } catch (RuntimeException ignored) {
            LOGGER.warning("NeoCat 环境配置无效或不可读取，SDK 降级为 no-op");
            return null;
        }
    }

    private static NeoCatClient createCore(ClientConfig config, MessageSender sender,
                                           String serviceName, String instanceId) {
        serviceName = requireText(serviceName, "serviceName");
        instanceId = requireText(instanceId, "instanceId");
        return new NeoCatClient(config, serviceName, instanceId, sender);
    }

    private static String readHeader(Function<String, String> getter, String name) {
        String value = getter.apply(name);
        if (Objects.isNull(value) || value.isBlank()) {
            value = getter.apply(name.toLowerCase(Locale.ROOT));
        }
        if (Objects.isNull(value)) {
            return "";
        }
        String trimmed = value.trim();
        return trimmed.length() > MAX_HEADER_LENGTH ? "" : trimmed;
    }

    private static String requireText(String value, String name) {
        if (Objects.isNull(value) || value.isBlank()) {
            throw new IllegalArgumentException("ClientConfig." + name + " 不能为空");
        }
        return value;
    }

}
