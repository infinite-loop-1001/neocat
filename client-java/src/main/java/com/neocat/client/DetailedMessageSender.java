package com.neocat.client;

/**
 * 包内扩展发送口：供内置 {@link HttpMessageSender} 返回服务端解析后的上报回执，
 * 同时保持公开 {@link MessageSender} 接口向后兼容。
 */
interface DetailedMessageSender extends MessageSender {

    SendResult sendDetailed(byte[] payload);
}
