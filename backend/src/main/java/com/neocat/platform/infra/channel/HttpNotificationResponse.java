package com.neocat.platform.infra.channel;

import lombok.Getter;

/**
 * 外部通知 HTTP 调用响应摘要。
 */
@Getter
public class HttpNotificationResponse {

    private final int statusCode;

    private final String body;

    public HttpNotificationResponse(int statusCode, String body) {
        this.statusCode = statusCode;
        this.body = body;
    }
}
