package com.neocat.spring

/**
 * 统一解码 SDK 上报的 IngestRequest 字节流。
 *
 * <p>同时兼容 shaded JAR（{@code com.neocat.client.shaded.protocol.ingest.v1}）与聚合构建 {@code test} 阶段的
 * 未打包类目录（{@code com.neocat.protocol.ingest.v1}），避免测试与内部打包布局强耦合。
 */
final class TestIngestDecoder {

    private static final Class<?> INGEST_REQUEST_CLASS = resolveClass(
            'com.neocat.client.shaded.protocol.ingest.v1.IngestRequest',
            'com.neocat.protocol.ingest.v1.IngestRequest')

    private static final Class<?> KIND_CLASS = resolveClass(
            'com.neocat.client.shaded.protocol.ingest.v1.Kind',
            'com.neocat.protocol.ingest.v1.Kind')

    private TestIngestDecoder() {
    }

    static Object parseRequest(byte[] payload) {
        return INGEST_REQUEST_CLASS.getMethod('parseFrom', byte[].class).invoke(null, [payload] as Object[])
    }

    static List<Object> parseTrees(Collection<byte[]> payloads) {
        return payloads.collect { parseRequest(it) }.collectMany { it.treesList }
    }

    @SuppressWarnings('unchecked')
    static Object kind(String name) {
        return Enum.valueOf((Class<? extends Enum>) KIND_CLASS, name)
    }

    private static Class<?> resolveClass(String... candidates) {
        for (String name : candidates) {
            try {
                return Class.forName(name)
            } catch (ClassNotFoundException ignored) {
                // 继续尝试下一个候选包路径
            }
        }
        throw new IllegalStateException('无法定位协议类：' + candidates.join(', '))
    }
}
