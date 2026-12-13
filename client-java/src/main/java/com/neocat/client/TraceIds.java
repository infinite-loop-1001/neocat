package com.neocat.client;

import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 无锁 W3C 兼容标识生成器：
 * <ul>
 *   <li>{@code traceId}：32 位小写十六进制（128-bit，保证非全 0）；</li>
 *   <li>{@code nodeId}：16 位小写十六进制（64-bit，保证非全 0）。</li>
 * </ul>
 */
final class TraceIds {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    static final int TRACE_ID_LENGTH = 32;

    static final int NODE_ID_LENGTH = 16;

    private TraceIds() {
    }

    static String newTraceId() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        long high = random.nextLong();
        long low = random.nextLong();
        while (high == 0L && low == 0L) {
            low = random.nextLong();
        }
        char[] chars = new char[TRACE_ID_LENGTH];
        writeHex(chars, 0, high);
        writeHex(chars, 16, low);
        return new String(chars);
    }

    static String newNodeId() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        long value = random.nextLong();
        while (value == 0L) {
            value = random.nextLong();
        }
        char[] chars = new char[NODE_ID_LENGTH];
        writeHex(chars, 0, value);
        return new String(chars);
    }

    static boolean isValidTraceId(String value) {
        return isValidLowerHex(value, TRACE_ID_LENGTH);
    }

    static boolean isValidNodeId(String value) {
        return isValidLowerHex(value, NODE_ID_LENGTH);
    }

    private static boolean isValidLowerHex(String value, int expectedLength) {
        if (Objects.isNull(value) || value.length() != expectedLength) {
            return false;
        }
        boolean allZero = true;
        for (int i = 0; i < expectedLength; i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
            if (c != '0') {
                allZero = false;
            }
        }
        return !allZero;
    }

    private static void writeHex(char[] out, int offset, long value) {
        for (int i = 15; i >= 0; i--) {
            out[offset + i] = HEX[(int) (value & 0x0FL)];
            value >>>= 4;
        }
    }
}
