package com.neocat.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.zip.GZIPOutputStream;

import com.google.protobuf.InvalidProtocolBufferException;
import com.neocat.protocol.ingest.v1.IngestResponse;
import com.neocat.protocol.ingest.v1.Status;

/**
 * 真实 HTTP 发送实现：JDK {@link HttpClient} + Protobuf（技术设计 04 §1）。
 *
 * <p>刻意只用 JDK：SDK 是零框架依赖的独立工件，接入方不必为了上报引入 Web 框架。
 * 非 2xx 抛 {@link IllegalStateException}（内部子类 {@link IngestSendException}）、
 * 网络失败抛 {@link UncheckedIOException}，都由 {@link NeoCat} 吞掉并计数——**不重试**，
 * 因为重试会把监控成本转移给业务线程（04 §5）。
 *
 * <p>共享令牌通过 {@code X-NC-Token} 发送，仅在配置非空时携带；
 * 序列化负载超过 {@code gzipThresholdBytes}（默认 64 KiB）且压缩收益为正时自动启用
 * {@code Content-Encoding: gzip}。
 */
public final class HttpMessageSender implements DetailedMessageSender {

    private static final String CONTENT_TYPE = "application/x-protobuf";

    private static final String CONTENT_ENCODING = "Content-Encoding";

    private static final String GZIP = "gzip";

    private static final String TOKEN_HEADER = "X-NC-Token";

    private final HttpClient client;

    private final URI endpoint;

    private final String token;

    private final Duration timeout;

    private final int gzipThresholdBytes;

    public HttpMessageSender(String endpoint) {
        this(endpoint, "", ClientConfig.DEFAULT_SEND_TIMEOUT_MILLIS, ClientConfig.DEFAULT_GZIP_THRESHOLD_BYTES);
    }

    public HttpMessageSender(String endpoint, String token, long timeoutMillis) {
        this(endpoint, token, timeoutMillis, ClientConfig.DEFAULT_GZIP_THRESHOLD_BYTES);
    }

    public HttpMessageSender(String endpoint, String token, long timeoutMillis, int gzipThresholdBytes) {
        this.endpoint = URI.create(Objects.requireNonNull(endpoint, "endpoint"));
        this.token = Objects.isNull(token) ? "" : token;
        this.timeout = Duration.ofMillis(Math.max(1L, timeoutMillis));
        this.gzipThresholdBytes = gzipThresholdBytes < 1
                ? ClientConfig.DEFAULT_GZIP_THRESHOLD_BYTES : gzipThresholdBytes;
        this.client = HttpClient.newBuilder().connectTimeout(this.timeout).build();
    }

    /** 按 {@link ClientConfig} 的令牌、超时与压缩阈值构造，避免调用方重复读取配置。 */
    public static HttpMessageSender of(ClientConfig config, String endpoint) {
        Objects.requireNonNull(config, "config");
        return new HttpMessageSender(endpoint, config.token(), config.sendTimeoutMillis(),
                config.gzipThresholdBytes());
    }

    @Override
    public void send(byte[] payload) {
        sendDetailed(payload);
    }

    @Override
    public SendResult sendDetailed(byte[] payload) {
        Objects.requireNonNull(payload, "payload");
        byte[] body = payload;
        boolean compressed = false;
        if (payload.length > gzipThresholdBytes) {
            byte[] candidate = gzip(payload);
            if (candidate.length < payload.length) {
                body = candidate;
                compressed = true;
            }
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", CONTENT_TYPE)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (compressed) {
            builder.header(CONTENT_ENCODING, GZIP);
        }
        if (!token.isBlank()) {
            builder.header(TOKEN_HEADER, token);
        }
        try {
            HttpResponse<byte[]> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            int statusCode = response.statusCode();
            IngestResponse parsed = parseResponse(response.body());
            if (statusCode / 100 != 2) {
                throw buildRejection(statusCode, parsed);
            }
            if (Objects.isNull(parsed)) {
                return SendResult.accepted(statusCode);
            }
            return new SendResult(
                    statusCode,
                    parsed.getStatus(),
                    parsed.getCode(),
                    parsed.getAcceptedTrees(),
                    parsed.getDuplicateTrees(),
                    parsed.getDroppedTrees(),
                    parsed.getRejectedTrees(),
                    parsed.getMessage());
        } catch (IOException e) {
            throw new UncheckedIOException("上报发送失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("上报发送被中断", e);
        }
    }

    private static byte[] gzip(byte[] raw) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(raw.length, 8192));
            try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
                gzip.write(raw);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("上报报文 Gzip 压缩失败", e);
        }
    }

    private static IngestResponse parseResponse(byte[] body) {
        if (Objects.isNull(body) || body.length == 0) {
            return null;
        }
        try {
            return IngestResponse.parseFrom(body);
        } catch (InvalidProtocolBufferException ignored) {
            return null;
        }
    }

    private static IngestSendException buildRejection(int statusCode, IngestResponse parsed) {
        if (Objects.isNull(parsed)) {
            return new IngestSendException(statusCode, Status.REJECTED, "",
                    "上报被拒绝：HTTP " + statusCode);
        }
        Status status = parsed.getStatus();
        String code = Objects.requireNonNullElse(parsed.getCode(), "");
        StringBuilder summary = new StringBuilder("上报被拒绝：HTTP ").append(statusCode);
        if (!Objects.equals(status, Status.STATUS_UNSPECIFIED) || !code.isBlank()) {
            summary.append(" (status=").append(status.name());
            if (!code.isBlank()) {
                summary.append(", code=").append(code);
            }
            summary.append(')');
        }
        return new IngestSendException(statusCode, status, code, summary.toString());
    }
}
