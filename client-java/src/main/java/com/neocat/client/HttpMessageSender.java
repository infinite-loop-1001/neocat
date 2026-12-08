package com.neocat.client;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;

/**
 * 真实 HTTP 发送实现：JDK {@link HttpClient} + Protobuf（技术设计 04 §1）。
 *
 * <p>刻意只用 JDK：SDK 是零框架依赖的独立工件，接入方不必为了上报引入 Web 框架。
 * 非 2xx 抛 {@link IllegalStateException}、网络失败抛 {@link UncheckedIOException}，
 * 都由 {@link NeoCat} 吞掉并丢弃这批数据——**不重试**，因为重试会把监控成本
 * 转移给业务线程（04 §5）。
 *
 * <p>共享令牌通过 {@code X-NC-Token} 发送，仅在配置非空时携带。
 * 当前服务端未解码 {@code Content-Encoding: gzip}，所以默认不压缩。
 */
public final class HttpMessageSender implements MessageSender {

    private static final String CONTENT_TYPE = "application/x-protobuf";

    private static final String TOKEN_HEADER = "X-NC-Token";

    private final HttpClient client;

    private final URI endpoint;

    private final String token;

    private final Duration timeout;

    public HttpMessageSender(String endpoint) {
        this(endpoint, "", 3000L);
    }

    public HttpMessageSender(String endpoint, String token, long timeoutMillis) {
        this.endpoint = URI.create(Objects.requireNonNull(endpoint, "endpoint"));
        this.token = Objects.isNull(token) ? "" : token;
        this.timeout = Duration.ofMillis(Math.max(1L, timeoutMillis));
        this.client = HttpClient.newBuilder().connectTimeout(this.timeout).build();
    }

    /** 按 {@link ClientConfig} 的令牌与超时构造，避免调用方重复读取配置。 */
    public static HttpMessageSender of(ClientConfig config, String endpoint) {
        Objects.requireNonNull(config, "config");
        return new HttpMessageSender(endpoint, config.token(), config.sendTimeoutMillis());
    }

    @Override
    public void send(byte[] payload) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", CONTENT_TYPE)
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload));
        if (!token.isBlank()) {
            builder.header(TOKEN_HEADER, token);
        }
        try {
            HttpResponse<Void> response = client.send(builder.build(), HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("上报被拒绝：HTTP " + response.statusCode());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("上报发送失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("上报发送被中断", e);
        }
    }
}
