package com.neocat.trace.infra.clickhouse

import com.neocat.trace.domain.tree.TraceNode
import com.neocat.trace.domain.tree.TraceTree
import com.neocat.trace.infra.clickhouse.row.TraceTreeRow
import spock.lang.Specification

import java.time.Instant

/** The adapter is under test; ClickHouse queries are isolated at their interface. */
class ClickHouseRawTreeStoreSpec extends Specification {

    static final Instant NOW = Instant.parse('2026-09-24T04:00:00Z')

    static final String TRACE_ID = '4bf92f3577b34da6a3ce929d0e0e4736'

    RawTreeQuery query = Mock()
    TreePayloadCodec codec = Mock()
    ClickHouseRawTreeStore store = new ClickHouseRawTreeStore(query, codec)

    static TraceTree tree(String messageId, String traceId, String callerNodeId) {
        new TraceTree(traceId, messageId, callerNodeId ? '' : messageId, '', callerNodeId,
                'order', 'order-ip', NOW.toEpochMilli(), 'fp-' + messageId,
                [new TraceNode('00f067aa0ba902b7', 'TRANSACTION', 'URL', '/a', '0',
                        NOW.toEpochMilli(), 12L, null, [:])])
    }

    static TraceTreeRow row(String messageId, String traceId, String callerNodeId) {
        new TraceTreeRow('order', 'order-ip', traceId, messageId, '', '', callerNodeId, NOW, 'fp-' + messageId, 'encoded')
    }

    def 'saving a tree writes traceId, callerNodeId, payload and relation'() {
        given:
        def input = tree("${TRACE_ID}-00f067aa0ba902b7", TRACE_ID, 'b7ad6b7169203331')

        when:
        store.save(input)

        then:
        1 * codec.encode(input.getNodes()) >> 'encoded'
        1 * query.insertTree({
            it.getTraceId() == TRACE_ID &&
                    it.getMessageId() == "${TRACE_ID}-00f067aa0ba902b7" &&
                    it.getCallerNodeId() == 'b7ad6b7169203331' &&
                    it.getFingerprint() == "fp-${TRACE_ID}-00f067aa0ba902b7" &&
                    it.getPayload() == 'encoded'
        })
        1 * query.insertRelation({
            it.getTraceId() == TRACE_ID &&
                    it.getMessageId() == "${TRACE_ID}-00f067aa0ba902b7" &&
                    it.getCallerNodeId() == 'b7ad6b7169203331'
        })
    }

    def 'a returned row is decoded without losing traceId, callerNodeId, timestamp or fingerprint'() {
        given:
        def node = tree('m1', TRACE_ID, 'b7ad6b7169203331').getNodes()[0]

        when:
        def result = store.findByMessageId('m1')

        then:
        1 * query.selectTree('m1') >> row('m1', TRACE_ID, 'b7ad6b7169203331')
        1 * codec.decode('encoded') >> [node]
        result.getTraceId() == TRACE_ID
        result.getMessageId() == 'm1'
        result.getCallerNodeId() == 'b7ad6b7169203331'
        result.getNodes() == [node]
        result.getFingerprint() == 'fp-m1'
    }

    def 'JdbcRawTreeQuery 能从 <traceId>-<nodeId> 复合 messageId 提取主键前缀'() {
        expect:
        JdbcRawTreeQuery.extractTraceIdPrefix("${TRACE_ID}-00f067aa0ba902b7") == TRACE_ID
        JdbcRawTreeQuery.extractTraceIdPrefix("legacy-message-id") == null
        JdbcRawTreeQuery.extractTraceIdPrefix("${TRACE_ID.toUpperCase()}-00f067aa0ba902b7") == null
    }

    def 'expired tree eviction never deletes the relation index'() {
        given:
        def threshold = NOW.minusSeconds(7 * 86400)

        when:
        def evicted = store.evictTreesOlderThan(threshold)
        def existed = store.everExisted('old')
        def tree = store.findByMessageId('old')

        then:
        1 * query.deleteTreesOlderThan(threshold) >> ['old']
        1 * query.existsRelation('old') >> true
        1 * query.selectTree('old') >> null
        evicted == ['old']
        existed
        tree == null
    }

    def 'fingerprint lookup reads persisted tree instead of an in-process cache'() {
        when:
        def present = store.fingerprintOf('m1')
        def missing = store.fingerprintOf('missing')

        then:
        1 * query.selectTree('m1') >> row('m1', TRACE_ID, '')
        1 * query.selectTree('missing') >> null
        present == 'fp-m1'
        missing == null
    }

    def 'service and time filters are passed through as exclusive range boundaries'() {
        given:
        def from = NOW.minusSeconds(3600)

        when:
        def trees = store.findByServiceAndTimeRange('order', from.toEpochMilli(), NOW.toEpochMilli())

        then:
        1 * query.selectTreesByServiceAndRange('order', from, NOW) >> []
        trees.isEmpty()
    }
}
