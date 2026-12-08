package com.neocat.client;

/**
 * 事件状态常量（对应协议 EVENT 节点，见技术设计 04 §3.2）。
 *
 * <p>Event 无耗时语义，也不参与分位；只有状态参与 Problem 派生。
 */
public final class Event {

    /** 成功状态常量，与协议约定一致。 */
    public static final String SUCCESS = "0";

    /** 失败状态常量。 */
    public static final String FAILURE = "ERROR";

    private Event() {
    }
}
