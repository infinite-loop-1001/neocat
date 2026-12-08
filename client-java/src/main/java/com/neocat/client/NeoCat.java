package com.neocat.client;

import java.util.Map;
import java.util.Objects;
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
        try {
            add(AtomicMessage.event(category, name, status));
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
     * 为当前线程的后续记录设置 Trace 关联。
     */
    public static void attachTrace(String rootMessageId, String parentMessageId) {
        TraceContext value = currentContext();
        if (Objects.nonNull(value)) {
            value.attachTrace(rootMessageId, parentMessageId);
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

    private static String requireText(String value, String name) {
        if (Objects.isNull(value) || value.isBlank()) {
            throw new IllegalArgumentException("ClientConfig." + name + " 不能为空");
        }
        return value;
    }

}
