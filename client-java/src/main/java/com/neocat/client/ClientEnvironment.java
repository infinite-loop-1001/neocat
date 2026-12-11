package com.neocat.client;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Objects;
import java.util.function.Function;

/**
 * SDK 启动配置读取：JVM 参数优先于环境变量，数值非法时使用默认值。
 */
final class ClientEnvironment {

    private final Function<String, String> properties;

    private final Function<String, String> environment;

    ClientEnvironment(Function<String, String> properties, Function<String, String> environment) {
        this.properties = properties;
        this.environment = environment;
    }

    static ClientConfig load() {
        return new ClientEnvironment(System::getProperty, System::getenv).read();
    }

    ClientConfig read() {
        String endpoint = text("neocat.endpoint", "NEOCAT_ENDPOINT", "");
        if (!endpoint.isBlank()) {
            URI uri = URI.create(endpoint);
            if ((!Objects.equals(uri.getScheme(), "http") && !Objects.equals(uri.getScheme(), "https"))
                    || Objects.isNull(uri.getHost()) || Objects.nonNull(uri.getUserInfo())) {
                throw new IllegalArgumentException("NeoCat endpoint 必须是无用户凭据的 HTTP(S) URL");
            }
        }
        String service = text("neocat.service.name", "NEOCAT_SERVICE_NAME", "");
        String instance = text("neocat.instance.id", "NEOCAT_INSTANCE_ID", "");
        if (instance.isBlank() && !endpoint.isBlank() && !service.isBlank()) {
            instance = localInstanceId();
        }
        return ClientConfig.builder()
                .endpoint(endpoint)
                .serviceName(service)
                .instanceId(instance)
                .token(text("neocat.token", "NEOCAT_TOKEN", ""))
                .queueCapacity((int) positive("neocat.queue.capacity", "NEOCAT_QUEUE_CAPACITY", 10_000, Integer.MAX_VALUE))
                .maxNodesPerTree((int) positive("neocat.max.nodes.per.tree", "NEOCAT_MAX_NODES_PER_TREE",
                        ClientConfig.DEFAULT_MAX_NODES_PER_TREE, Integer.MAX_VALUE))
                .batchSize((int) positive("neocat.batch.size", "NEOCAT_BATCH_SIZE",
                        ClientConfig.DEFAULT_BATCH_SIZE, Integer.MAX_VALUE))
                .maxBatchBytes((int) positive("neocat.max.batch.bytes", "NEOCAT_MAX_BATCH_BYTES",
                        ClientConfig.DEFAULT_MAX_BATCH_BYTES, Integer.MAX_VALUE))
                .gzipThresholdBytes((int) positive("neocat.gzip.threshold.bytes", "NEOCAT_GZIP_THRESHOLD_BYTES",
                        ClientConfig.DEFAULT_GZIP_THRESHOLD_BYTES, Integer.MAX_VALUE))
                .flushIntervalMillis(positive("neocat.flush.interval.millis", "NEOCAT_FLUSH_INTERVAL_MILLIS",
                        ClientConfig.DEFAULT_FLUSH_INTERVAL_MILLIS, Long.MAX_VALUE))
                .sendTimeoutMillis(positive("neocat.send.timeout.millis", "NEOCAT_SEND_TIMEOUT_MILLIS",
                        ClientConfig.DEFAULT_SEND_TIMEOUT_MILLIS, Long.MAX_VALUE))
                .build();
    }

    private String text(String property, String variable, String fallback) {
        String value = properties.apply(property);
        if (Objects.isNull(value) || value.isBlank()) {
            value = environment.apply(variable);
        }
        return Objects.isNull(value) || value.isBlank() ? fallback : value.trim();
    }

    private long positive(String property, String variable, long fallback, long maximum) {
        try {
            long value = Long.parseLong(text(property, variable, Long.toString(fallback)));
            return value > 0 && value <= maximum ? value : fallback;
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private String localInstanceId() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (UnknownHostException | SecurityException ignored) {
            return "unknown";
        }
    }
}
