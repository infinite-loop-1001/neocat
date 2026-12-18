package com.neocat.trace.domain.tree

import spock.lang.Specification

import java.time.Duration
import java.time.Instant

/**
 * W3C Tree Merge 组装与单服务 MessageTree 查询规格（技术方案 14 §4）。
 */
class TraceAssembleSpec extends Specification {

    static final Instant NOW = Instant.parse("2026-09-24T04:00:00Z")

    static final Duration RETENTION = Duration.ofDays(7)

    static final String TRACE_ID = TraceFixtures.DEFAULT_TRACE_ID

    // ── Tree Merge：按 callerNodeId 移接子树 ─────────────────

    def "按 traceId 组装三层调用链，下游 MessageTree 精准移接到对应上游 CALL 事务节点下"() {
        given:
        long t0 = NOW.minusSeconds(10).toEpochMilli()
        def gw = TraceFixtures.treeWithRemoteCall(TRACE_ID, "${TRACE_ID}-a1", "", "gateway", "a1", "a2", "order", t0, 80L)
        def order = TraceFixtures.treeWithRemoteCall(TRACE_ID, "${TRACE_ID}-b1", "a2", "order", "b1", "b2", "pay", t0 + 5, 50L)
        def pay = TraceFixtures.tree(TRACE_ID, "${TRACE_ID}-c1", "b2", "pay", "c1", Instant.ofEpochMilli(t0 + 10))
        def store = Stub(RawTreeStore) {
            findByTraceId(TRACE_ID) >> [pay, gw, order]
        }

        when:
        def result = new TraceAssembler(store).assemble(TRACE_ID, NOW, RETENTION)

        then:
        result.usable()
        result.traceId == TRACE_ID
        result.focusMessageId == null
        result.missingTrees == 0
        result.expiredTrees == 0
        !result.truncated
        result.roots.size() == 1

        def gwRoot = result.roots[0]
        gwRoot.serviceName == "gateway"
        gwRoot.nodeId == "a1"
        gwRoot.treeRoot

        def gwCall = gwRoot.children[0]
        gwCall.nodeId == "a2"
        !gwCall.treeRoot

        def orderRoot = gwCall.children[0]
        orderRoot.serviceName == "order"
        orderRoot.nodeId == "b1"
        orderRoot.treeRoot

        def payRoot = orderRoot.children[0].children[0]
        payRoot.serviceName == "pay"
        payRoot.nodeId == "c1"
        payRoot.treeRoot
    }

    def "同时携带 parentMessageId 与 callerNodeId 时优先精确匹配来源树节点；callerNodeId 未命中时回退挂到来源树根"() {
        given:
        long t0 = NOW.minusSeconds(10).toEpochMilli()
        def gw = new TraceTree(TRACE_ID, "${TRACE_ID}-a1", "${TRACE_ID}-a1", "", "", "gateway", "10.0.0.1", t0, "fp-gw", [
                TraceFixtures.tx("a1", null, "URL", "POST /gw", "0", 80L, t0, null),
                TraceFixtures.tx("dup", "a1", "CALL", "POST /order", "0", 40L, t0 + 5, "order"),
        ])
        def order = new TraceTree(TRACE_ID, "${TRACE_ID}-b1", "${TRACE_ID}-a1", "${TRACE_ID}-a1", "dup", "order", "10.0.0.2", t0 + 6, "fp-order", [
                TraceFixtures.tx("b1", null, "URL", "POST /order", "0", 35L, t0 + 6, null),
                TraceFixtures.tx("dup", "b1", "CALL", "POST /pay", "0", 20L, t0 + 10, "pay"),
        ])
        def pay = new TraceTree(TRACE_ID, "${TRACE_ID}-c1", "${TRACE_ID}-a1", "${TRACE_ID}-b1", "dup", "pay", "10.0.0.3", t0 + 12, "fp-pay", [
                TraceFixtures.tx("c1", null, "URL", "POST /pay", "0", 15L, t0 + 12, null),
        ])
        def audit = new TraceTree(TRACE_ID, "${TRACE_ID}-d1", "${TRACE_ID}-a1", "${TRACE_ID}-c1", "proxy-span-9999", "audit", "10.0.0.4", t0 + 14, "fp-audit", [
                TraceFixtures.tx("d1", null, "URL", "POST /audit", "0", 5L, t0 + 14, null),
        ])
        def store = Stub(RawTreeStore) {
            findByTraceId(TRACE_ID) >> [gw, order, pay, audit]
            relationsByTraceId(TRACE_ID) >> []
        }

        when:
        def result = new TraceAssembler(store).assemble(TRACE_ID, NOW, RETENTION)

        then: "pay 精准挂到 order 树内的 dup 节点，而不是 gateway 的 dup；audit 经非 NeoCat 代理后仍回退挂到来源树 pay 的根节点"
        result.usable()
        result.roots.size() == 1
        def gwCall = result.roots[0].children.find { it.nodeId == "dup" }
        def orderRoot = gwCall.children[0]
        orderRoot.serviceName == "order"
        def orderCall = orderRoot.children.find { it.nodeId == "dup" }
        def payRoot = orderCall.children[0]
        payRoot.serviceName == "pay"
        payRoot.children.size() == 1
        payRoot.children[0].serviceName == "audit"
        payRoot.children[0].treeRoot
    }

    def "从下游 messageId 反查整条 Trace 时自动定位 traceId 并回传 focusMessageId"() {
        given:
        long t0 = NOW.minusSeconds(10).toEpochMilli()
        def gw = TraceFixtures.treeWithRemoteCall(TRACE_ID, "${TRACE_ID}-a1", "", "gateway", "a1", "a2", "order", t0, 80L)
        def order = TraceFixtures.tree(TRACE_ID, "${TRACE_ID}-b1", "a2", "order", "b1", Instant.ofEpochMilli(t0 + 5))
        def store = Stub(RawTreeStore) {
            findByTraceId("${TRACE_ID}-b1") >> []
            findByMessageId("${TRACE_ID}-b1") >> order
            findByTraceId(TRACE_ID) >> [gw, order]
        }

        when:
        def result = new TraceAssembler(store).assemble("${TRACE_ID}-b1", NOW, RETENTION)

        then:
        result.usable()
        result.traceId == TRACE_ID
        result.focusMessageId == "${TRACE_ID}-b1"
        result.roots[0].serviceName == "gateway"
        result.roots[0].children[0].children[0].serviceName == "order"
    }

    def "同一服务内先后两次调用同一下游服务：第一次收到、第二次丢树时精准标出第二次缺失"() {
        given:
        long t0 = NOW.minusSeconds(5).toEpochMilli()
        def order = TraceFixtures.treeWithNodes(TRACE_ID, "${TRACE_ID}-o1", "", "order", Instant.ofEpochMilli(t0), [
                TraceFixtures.tx("o1", null, "URL", "POST /orders", "0", 120L, t0, null),
                TraceFixtures.tx("o2", "o1", "CALL", "POST /stock/check", "0", 20L, t0 + 10, "stock"),
                TraceFixtures.tx("o3", "o1", "CALL", "POST /stock/deduct", "ERROR", 50L, t0 + 40, "stock"),
        ])
        def stockCheck = TraceFixtures.tree(TRACE_ID, "${TRACE_ID}-s1", "o2", "stock", "s1", Instant.ofEpochMilli(t0 + 12))
        def store = Mock(RawTreeStore)

        when:
        def result = new TraceAssembler(store).assemble(TRACE_ID, NOW, RETENTION)

        then: "关系索引仅一次性查询，不产生循环 N+1"
        1 * store.findByTraceId(TRACE_ID) >> [order, stockCheck]
        1 * store.relationsByTraceId(TRACE_ID) >> []
        result.missingTrees == 1
        result.expiredTrees == 0

        def checkCall = result.roots[0].children.find { it.nodeId == "o2" }
        checkCall.children.size() == 1
        checkCall.children[0].availability == NodeAvailability.PRESENT
        checkCall.children[0].serviceName == "stock"

        def deductCall = result.roots[0].children.find { it.nodeId == "o3" }
        deductCall.children.size() == 1
        deductCall.children[0].availability == NodeAvailability.MISSING
        deductCall.children[0].serviceName == "stock"
        deductCall.children[0].nodeId == "missing:stock:o3"
        deductCall.children[0].treeRoot
    }

    def "下游树曾收到但已过期时在对应 CALL 节点下挂接 EXPIRED 占位子树（与 MISSING 区分）"() {
        given:
        long t0 = NOW.minusSeconds(5).toEpochMilli()
        def order = TraceFixtures.treeWithRemoteCall(TRACE_ID, "${TRACE_ID}-o1", "", "order", "o1", "o2", "pay", t0, 40L)
        def expiredRel = new TraceRelation(TRACE_ID, "${TRACE_ID}-p1", "", "", "o2", "pay", "10.0.1.2",
                NOW.minus(Duration.ofDays(10)).toEpochMilli())
        def store = Stub(RawTreeStore) {
            findByTraceId(TRACE_ID) >> [order]
            relationsByTraceId(TRACE_ID) >> [expiredRel]
        }

        when:
        def result = new TraceAssembler(store).assemble(TRACE_ID, NOW, RETENTION)

        then:
        result.missingTrees == 0
        result.expiredTrees == 1
        def placeholder = result.roots[0].children[0].children[0]
        placeholder.availability == NodeAvailability.EXPIRED
        placeholder.serviceName == "pay"
        placeholder.messageId == "${TRACE_ID}-p1"
        placeholder.missingReason.contains("留存期")
    }

    def "外部非 NeoCat 网关扇出多个 NeoCat 服务时，返回多根森林而不丢失任何子树"() {
        given:
        long t0 = NOW.minusSeconds(5).toEpochMilli()
        def order = TraceFixtures.tree(TRACE_ID, "${TRACE_ID}-o1", "external00000001", "order", "o1", Instant.ofEpochMilli(t0))
        def user = TraceFixtures.tree(TRACE_ID, "${TRACE_ID}-u1", "external00000001", "user", "u1", Instant.ofEpochMilli(t0 + 1))
        def store = Stub(RawTreeStore) {
            findByTraceId(TRACE_ID) >> [order, user]
        }

        when:
        def result = new TraceAssembler(store).assemble(TRACE_ID, NOW, RETENTION)

        then:
        result.usable()
        result.roots.size() == 2
        result.roots*.serviceName == ["order", "user"]
        result.roots.every { it.treeRoot }
    }

    def "整条 Trace 超期与从未收到严格区分"() {
        given:
        def store = Stub(RawTreeStore) {
            findByTraceId("expired-trace") >> []
            findByMessageId("expired-trace") >> null
            everExistedByTraceId("expired-trace") >> true
            findByTraceId("ghost-trace") >> []
            findByMessageId("ghost-trace") >> null
            everExistedByTraceId("ghost-trace") >> false
            everExisted("ghost-trace") >> false
        }
        def assembler = new TraceAssembler(store)

        when:
        def expired = assembler.assemble("expired-trace", NOW, RETENTION)
        def missing = assembler.assemble("ghost-trace", NOW, RETENTION)

        then:
        expired.expired && !expired.missing && !expired.usable()
        missing.missing && !missing.expired && !missing.usable()
    }

    def "超大 Trace 触发树数保护上限并标记 truncated"() {
        given:
        def trees = (0..<(TraceAssembler.MAX_TREES + 5)).collect { idx ->
            def nodeId = String.format("%016x", idx + 1)
            TraceFixtures.tree(TRACE_ID, "${TRACE_ID}-${nodeId}", "", "svc", nodeId, NOW.minusSeconds(5))
        }
        def store = Stub(RawTreeStore) {
            findByTraceId(TRACE_ID) >> trees
        }

        when:
        def result = new TraceAssembler(store).assemble(TRACE_ID, NOW, RETENTION)

        then:
        result.usable()
        result.truncated
        result.roots.size() == TraceAssembler.MAX_TREES
    }

    // ── 单服务 MessageTreeQueryService ────────────────────────

    def "单服务抽检查询只读当前服务的 MessageTree，不触发按 traceId 跨服务组装"() {
        given:
        def order = TraceFixtures.tree(TRACE_ID, "${TRACE_ID}-o1", "a2", "order", "o1", NOW.minusSeconds(10))
        def store = Mock(RawTreeStore)
        def service = new MessageTreeQueryService(store)

        when:
        def result = service.find("${TRACE_ID}-o1", NOW, RETENTION)

        then:
        1 * store.findByMessageId("${TRACE_ID}-o1") >> order
        0 * store.findByTraceId(_)
        result.usable()
        result.tree.serviceName == "order"
        result.tree.traceId == TRACE_ID
    }

    def "单服务 MessageTree 超期返回 expired、不存在返回 missing"() {
        given:
        def oldTree = TraceFixtures.tree(TRACE_ID, "old-m", "", "order", "o1", NOW.minus(Duration.ofDays(8)))
        def store = Stub(RawTreeStore) {
            findByMessageId("old-m") >> oldTree
            findByMessageId("evicted-m") >> null
            everExisted("evicted-m") >> true
            findByMessageId("none-m") >> null
            everExisted("none-m") >> false
        }
        def service = new MessageTreeQueryService(store)

        expect:
        service.find("old-m", NOW, RETENTION).expired
        service.find("evicted-m", NOW, RETENTION).expired
        service.find("none-m", NOW, RETENTION).missing
    }
}
