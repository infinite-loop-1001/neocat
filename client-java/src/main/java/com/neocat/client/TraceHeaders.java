package com.neocat.client;

/**
 * 跨服务 W3C Trace Context 与 MQ 单跳延迟的统一 Header 名称常量。
 */
public final class TraceHeaders {

    /** W3C Trace Context 主传播头：{@code 00-<traceId>-<callerNodeId>-<flags>}。 */
    public static final String TRACEPARENT = "traceparent";

    /** W3C Trace Context 多厂商扩展状态头。 */
    public static final String TRACESTATE = "tracestate";

    /** MQ 消息发送时间戳（epoch millis），仅用于消费端计算单跳延迟，不参与 Trace 传播。 */
    public static final String SEND_TIME = "X-NC-Send-Time";

    private TraceHeaders() {
    }
}
