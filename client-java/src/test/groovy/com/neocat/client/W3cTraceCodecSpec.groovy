package com.neocat.client

import spock.lang.Specification
import spock.lang.Unroll

class W3cTraceCodecSpec extends Specification {

    def "合法 v00 traceparent 与 tracestate 正确解析并按 v00 输出"() {
        when:
        def parsed = W3cTraceCodec.parse(
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
                "rojo=00f067aa0ba902b7, congo=t61rcWkgMzE, tenant@vendor=v1")

        then:
        parsed != null
        parsed.traceId == "4bf92f3577b34da6a3ce929d0e0e4736"
        parsed.callerNodeId == "00f067aa0ba902b7"
        parsed.traceFlags == "01"
        parsed.traceState == "rojo=00f067aa0ba902b7,congo=t61rcWkgMzE,tenant@vendor=v1"
        W3cTraceCodec.formatTraceparent(parsed.traceId, "b7ad6b7169203331", parsed.traceFlags) ==
                "00-4bf92f3577b34da6a3ce929d0e0e4736-b7ad6b7169203331-01"
    }

    def "高于 00 的未来版本遵循 W3C 向前兼容规则解析前 55 字符，出站按 00 写出"() {
        when:
        def parsed = W3cTraceCodec.parse(
                "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00-extra-future-field",
                "envoy=abc")

        then:
        parsed != null
        parsed.traceId == "4bf92f3577b34da6a3ce929d0e0e4736"
        parsed.callerNodeId == "00f067aa0ba902b7"
        parsed.traceFlags == "00"
        parsed.traceState == "envoy=abc"
        W3cTraceCodec.formatTraceparent(parsed.traceId, parsed.callerNodeId, parsed.traceFlags) ==
                "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-00"
    }

    @Unroll
    def "非法 traceparent（#desc）被严格拒绝"() {
        expect:
        W3cTraceCodec.parse(header, "envoy=abc") == null

        where:
        desc              | header
        "null"            | null
        "空串"            | ""
        "版本 ff"         | "ff-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01"
        "全 0 trace-id"   | "00-00000000000000000000000000000000-00f067aa0ba902b7-01"
        "全 0 parent-id"  | "00-4bf92f3577b34da6a3ce929d0e0e4736-0000000000000000-01"
        "大写十六进制"    | "00-4BF92F3577B34DA6A3CE929D0E0E4736-00f067aa0ba902b7-01"
        "v00 带多余尾缀"  | "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01-extra"
        "未来版缺分隔符"  | "01-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01extra"
        "长度不足"        | "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7"
    }

    def "tracestate 保持相对顺序、过滤非法条目并在 32 项上限时从右侧截断"() {
        given:
        def raw = ((1..40).collect { "v$it=val$it" } + ["INVALID=1", "bad=trail ", "ok=a=b"]).join(",")

        when:
        def normalized = W3cTraceCodec.normalizeTraceState(raw)
        def entries = normalized.split(",")

        then:
        entries.length == 32
        entries[0] == "v1=val1"
        entries[31] == "v32=val32"
    }

    def "tracestate 中的 neocat 厂商项正确编解码 parentMessageId 与 rootMessageId，并按 W3C 规范置于头部且保留其他厂商"() {
        given:
        def traceId = "4bf92f3577b34da6a3ce929d0e0e4736"
        def msgA = "${traceId}-00f067aa0ba902b7"
        def msgB = "${traceId}-b7ad6b7169203331"

        when: "在已有其他厂商与旧 neocat 条目时写入新的 neocat 厂商项"
        def formatted = W3cTraceCodec.formatTraceStateWithNeoCat(
                "envoy=abc,neocat=p:${msgA};r:${msgA},congo=xyz", msgB, msgA)
        def parsed = W3cTraceCodec.parse("00-${traceId}-b7ad6b7169203331-01", formatted)

        then: "最新 neocat 条目移至最左侧且去重，其他厂商顺序保持不变"
        formatted == "neocat=p:${msgB};r:${msgA},envoy=abc,congo=xyz"
        parsed != null
        parsed.parentMessageId == msgB
        parsed.rootMessageId == msgA
        parsed.traceState == formatted
    }

    def "入站 neocat 条目中的复合 messageId 与 traceparent 的 traceId 错配时被忽略，防止跨链路污染"() {
        given:
        def currentTraceId = "4bf92f3577b34da6a3ce929d0e0e4736"
        def staleTraceId = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

        when:
        def parsed = W3cTraceCodec.parse(
                "00-${currentTraceId}-00f067aa0ba902b7-01",
                "neocat=p:${staleTraceId}-1111111111111111;r:${staleTraceId}-2222222222222222,envoy=abc")

        then:
        parsed != null
        parsed.traceId == currentTraceId
        parsed.callerNodeId == "00f067aa0ba902b7"
        parsed.parentMessageId == ""
        parsed.rootMessageId == ""
    }

    def "同一请求内多次远程调用生成互不相同的 callerNodeId 写入 traceparent"() {
        given:
        def sender = new CollectingSender()
        NeoCat.init(ClientConfig.builder().queueCapacity(100).flushIntervalMillis(10).build(), "order", "10.0.0.8", sender)
        def headers1 = [:]
        def headers2 = [:]

        when:
        try (def root = NeoCat.newTransaction("URL", "POST /orders")) {
            try (def c1 = NeoCat.newRemoteCall("stock", "HTTP", "POST /stock/check")) {
                NeoCat.injectTrace { k, v -> headers1[k] = v }
            }
            try (def c2 = NeoCat.newRemoteCall("stock", "HTTP", "POST /stock/deduct")) {
                NeoCat.injectTrace { k, v -> headers2[k] = v }
            }
        }
        NeoCat.awaitFlush(2000)

        then:
        def tree = sender.trees()[0]
        def call1 = tree.getNodes(1)
        def call2 = tree.getNodes(2)
        call1.nodeId != call2.nodeId
        headers1[TraceHeaders.TRACEPARENT] == "00-${tree.traceId}-${call1.nodeId}-01"
        headers2[TraceHeaders.TRACEPARENT] == "00-${tree.traceId}-${call2.nodeId}-01"

        cleanup:
        NeoCat.clearTrace()
        NeoCat.shutdown(300)
    }
}
