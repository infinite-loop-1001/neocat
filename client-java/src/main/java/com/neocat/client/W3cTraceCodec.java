package com.neocat.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * W3C Trace Context Level 1 编解码器（{@code traceparent} + {@code tracestate}）。
 *
 * <p>严格遵循 W3C 推荐标准：
 * <ul>
 *   <li>{@code traceparent} 仅接受小写十六进制；{@code version == "ff"}、全 0 {@code trace-id} 或全 0 {@code parent-id} 视为非法；</li>
 *   <li>支持未来版本（{@code version > "00"}）向前兼容：总长 &gt; 55 且第 56 位为 {@code '-'} 时解析前 55 字符；</li>
 *   <li>{@code traceparent} 缺失或非法时整体忽略，同时丢弃旧的 {@code tracestate}；</li>
 *   <li>{@code tracestate} 保留多厂商条目相对顺序，最多保留 32 项，超限时从右侧截断。</li>
 * </ul>
 */
final class W3cTraceCodec {

    private static final String VERSION_00 = "00";

    private static final String INVALID_VERSION = "ff";

    private static final int TRACEPARENT_V0_LENGTH = 55;

    private static final int MAX_TRACESTATE_ENTRIES = 32;

    private static final int MAX_TRACESTATE_HEADER_LENGTH = 4096;

    private static final int MAX_TRACESTATE_KEY_LENGTH = 256;

    private static final int MAX_TRACESTATE_VALUE_LENGTH = 256;

    private W3cTraceCodec() {
    }

    static W3cTraceContext parse(String traceparent, String tracestate) {
        if (Objects.isNull(traceparent)) {
            return null;
        }
        String trimmed = traceparent.trim();
        if (trimmed.length() < TRACEPARENT_V0_LENGTH) {
            return null;
        }
        String version = trimmed.substring(0, 2);
        if (!isTwoLowerHex(version) || Objects.equals(INVALID_VERSION, version)) {
            return null;
        }
        if (Objects.equals(VERSION_00, version)) {
            if (trimmed.length() != TRACEPARENT_V0_LENGTH) {
                return null;
            }
        } else if (trimmed.length() > TRACEPARENT_V0_LENGTH && trimmed.charAt(TRACEPARENT_V0_LENGTH) != '-') {
            return null;
        }
        if (trimmed.charAt(2) != '-' || trimmed.charAt(35) != '-' || trimmed.charAt(52) != '-') {
            return null;
        }
        String traceId = trimmed.substring(3, 35);
        String callerNodeId = trimmed.substring(36, 52);
        String flags = trimmed.substring(53, 55);
        if (!TraceIds.isValidTraceId(traceId) || !TraceIds.isValidNodeId(callerNodeId) || !isTwoLowerHex(flags)) {
            return null;
        }
        String normalizedState = normalizeTraceState(tracestate);
        return new W3cTraceContext(traceId, callerNodeId, flags, normalizedState);
    }

    static String formatTraceparent(String traceId, String nodeId, String traceFlags) {
        if (!TraceIds.isValidTraceId(traceId) || !TraceIds.isValidNodeId(nodeId)) {
            return "";
        }
        String flags = isTwoLowerHex(traceFlags) ? traceFlags : W3cTraceContext.DEFAULT_FLAGS;
        return VERSION_00 + "-" + traceId + "-" + nodeId + "-" + flags;
    }

    static String normalizeTraceState(String raw) {
        if (Objects.isNull(raw) || raw.isBlank() || raw.length() > MAX_TRACESTATE_HEADER_LENGTH) {
            return "";
        }
        Map<String, String> entries = new LinkedHashMap<>();
        String[] parts = raw.split(",");
        for (String part : parts) {
            String member = part.trim();
            if (member.isEmpty()) {
                continue;
            }
            int eq = member.indexOf('=');
            if (eq <= 0 || eq == member.length() - 1) {
                continue;
            }
            String key = member.substring(0, eq);
            String value = member.substring(eq + 1);
            if (!isValidTraceStateKey(key) || !isValidTraceStateValue(value)) {
                continue;
            }
            if (!entries.containsKey(key) && entries.size() < MAX_TRACESTATE_ENTRIES) {
                entries.put(key, value);
            }
        }
        if (entries.isEmpty()) {
            return "";
        }
        List<String> formatted = new ArrayList<>(entries.size());
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            formatted.add(entry.getKey() + "=" + entry.getValue());
        }
        return String.join(",", formatted);
    }

    static boolean isTwoLowerHex(String value) {
        if (Objects.isNull(value) || value.length() != 2) {
            return false;
        }
        return isLowerHexChar(value.charAt(0)) && isLowerHexChar(value.charAt(1));
    }

    private static boolean isLowerHexChar(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
    }

    private static boolean isValidTraceStateKey(String key) {
        if (key.isEmpty() || key.length() > MAX_TRACESTATE_KEY_LENGTH) {
            return false;
        }
        int at = key.indexOf('@');
        if (at < 0) {
            return isSimpleKey(key);
        }
        if (at == 0 || at != key.lastIndexOf('@')) {
            return false;
        }
        String tenant = key.substring(0, at);
        String vendor = key.substring(at + 1);
        return tenant.length() <= 241 && vendor.length() >= 1 && vendor.length() <= 14
                && isTenantKey(tenant) && isSimpleKey(vendor);
    }

    private static boolean isSimpleKey(String value) {
        char first = value.charAt(0);
        if (first < 'a' || first > 'z') {
            return false;
        }
        for (int i = 1; i < value.length(); i++) {
            if (!isKeyBodyChar(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isTenantKey(String value) {
        char first = value.charAt(0);
        boolean validStart = (first >= 'a' && first <= 'z') || (first >= '0' && first <= '9');
        if (!validStart) {
            return false;
        }
        for (int i = 1; i < value.length(); i++) {
            if (!isKeyBodyChar(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isKeyBodyChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                || c == '_' || c == '-' || c == '*' || c == '/';
    }

    private static boolean isValidTraceStateValue(String value) {
        if (value.isEmpty() || value.length() > MAX_TRACESTATE_VALUE_LENGTH) {
            return false;
        }
        if (value.charAt(value.length() - 1) == ' ') {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7e || c == ',' || c == '=') {
                return false;
            }
        }
        return true;
    }
}
