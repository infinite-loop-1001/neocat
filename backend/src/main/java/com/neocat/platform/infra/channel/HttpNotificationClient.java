package com.neocat.platform.infra.channel;

/**
 * 外部通知 JSON POST 客户端抽象，便于离线单测隔离网络请求。
 */
public interface HttpNotificationClient {

    HttpNotificationResponse postJson(String url, String jsonBody, long timeoutMs);
}
