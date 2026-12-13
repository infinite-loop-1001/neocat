package com.neocat.platform.infra.channel;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * 基于 JDK 17 {@link HttpClient} 的 JSON POST 实现；自动遵循系统代理，错误摘要不含请求 URL。
 */
@Component
public class JdkHttpNotificationClient implements HttpNotificationClient {

    private final HttpClient client;

    public JdkHttpNotificationClient() {
        this.client = HttpClient.newBuilder()
                .proxy(ProxySelector.getDefault())
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public HttpNotificationResponse postJson(String url, String jsonBody, long timeoutMs) {
        long effectiveTimeout = timeoutMs > 0 ? timeoutMs : 5000L;
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofMillis(effectiveTimeout))
                .header("Content-Type", "application/json; charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new HttpNotificationResponse(response.statusCode(), response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("HTTP 请求被中断");
        } catch (IOException e) {
            throw new IllegalStateException("HTTP 网络请求失败：" + e.getClass().getSimpleName());
        }
    }
}
