package com.neocat.client;

/**
 * 跨服务 / MQ 透传的统一 Header 名称常量。
 */
public final class TraceHeaders {

    /** 跨服务 Trace 根标识（对应协议 {@code root_message_id}）。 */
    public static final String ROOT_ID = "X-NC-Root-Id";

    /** 直接上游树标识（对应协议 {@code parent_message_id}）。 */
    public static final String PARENT_ID = "X-NC-Parent-Id";

    /** MQ 消息发送时间戳（epoch millis），供消费端计算端到端延迟。 */
    public static final String SEND_TIME = "X-NC-Send-Time";

    private TraceHeaders() {
    }
}
