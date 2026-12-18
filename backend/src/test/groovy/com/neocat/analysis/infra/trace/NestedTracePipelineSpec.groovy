package com.neocat.analysis.infra.trace

import com.fasterxml.jackson.databind.ObjectMapper
import com.neocat.analysis.domain.analyzer.EventAnalyzer
import com.neocat.analysis.domain.analyzer.ProblemAnalyzer
import com.neocat.analysis.domain.analyzer.RealtimeConsumer
import com.neocat.analysis.domain.analyzer.TransactionAnalyzer
import com.neocat.analysis.domain.bucket.SeriesKey
import com.neocat.analysis.domain.bucket.SeriesKind
import com.neocat.analysis.infra.store.InMemoryHourlyReportStore
import com.neocat.ingest.domain.tree.MessageTree
import com.neocat.ingest.domain.tree.NodeKind
import com.neocat.ingest.domain.tree.RawNode
import com.neocat.ingest.domain.validation.FingerprintCalculator
import com.neocat.ingest.domain.validation.TreeValidator
import com.neocat.ingest.infra.protocol.IngestRequestMapper
import com.neocat.protocol.ingest.v1.IngestRequest
import com.neocat.protocol.ingest.v1.Kind
import com.neocat.protocol.ingest.v1.Node
import com.neocat.protocol.ingest.v1.RemoteCall
import com.neocat.trace.api.http.convert.TraceConvert
import com.neocat.trace.domain.tree.MessageTreeQueryService
import com.neocat.trace.domain.tree.RawTreeStore
import com.neocat.trace.domain.tree.TraceAssembler
import com.neocat.trace.domain.tree.TraceTree
import com.neocat.trace.infra.clickhouse.ClickHouseRawTreeStore
import com.neocat.trace.infra.clickhouse.JsonTreePayloadCodec
import com.neocat.trace.infra.clickhouse.RawTreeQuery
import com.neocat.trace.infra.clickhouse.row.TraceTreeRow
import org.mapstruct.factory.Mappers
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

class NestedTracePipelineSpec extends Specification {

    static final long T = Instant.parse('2026-10-28T01:01:00Z').toEpochMilli()

    static final String TRACE_ID = '4bf92f3577b34da6a3ce929d0e0e4736'

    static RawNode node(String id, NodeKind kind, String category, String parent, long duration = 0, String status = '0') {
        new RawNode(id, kind, category, id, status, T, duration, parent, null, null, null, null, [:])
    }

    def '多层事务 Event 独立计数一次，父耗时不扣子耗时，原始归档完整保留本地关系'() {
        given:
        def tree = new MessageTree('s', 'i', TRACE_ID, "${TRACE_ID}-0000000000000001",
                "${TRACE_ID}-0000000000000001", '', '', T, [
                node('0000000000000001', NodeKind.TRANSACTION, 'URL', null, 100),
                node('0000000000000002', NodeKind.TRANSACTION, 'SQL', '0000000000000001', 30, 'ERROR'),
                node('0000000000000003', NodeKind.TRANSACTION, 'SQL', '0000000000000002', 10),
                node('0000000000000004', NodeKind.EVENT, 'business', '0000000000000003')])
        def reports = new InMemoryHourlyReportStore()
        def rawStore = Mock(RawTreeStore)
        def archive = new TraceArchiveAnalyzer(rawStore, Mappers.getMapper(TraceArchiveMapper), new FingerprintCalculator())
        def consumer = new RealtimeConsumer([new TransactionAnalyzer(reports), new EventAnalyzer(reports),
                new ProblemAnalyzer(reports, 50, 20, 100, 100), archive])
        TraceTree saved

        when:
        def result = consumer.consume(tree)

        then:
        1 * rawStore.save(_) >> { TraceTree value -> saved = value }
        !result.anyFailed()
        reports.bucket(SeriesKey.of('s', SeriesKind.TRANSACTION, 'URL', '0000000000000001'), Instant.ofEpochMilli(T)).count() == 1
        reports.bucket(SeriesKey.of('s', SeriesKind.TRANSACTION, 'URL', '0000000000000001'), Instant.ofEpochMilli(T)).durationSum() == 100
        reports.bucket(SeriesKey.of('s', SeriesKind.TRANSACTION, 'SQL', '0000000000000003'), Instant.ofEpochMilli(T)).count() == 1
        reports.bucket(SeriesKey.of('s', SeriesKind.EVENT, 'business', '0000000000000004'), Instant.ofEpochMilli(T)).count() == 1
        saved.nodes*.parentNodeId == [null, '0000000000000001', '0000000000000002', '0000000000000003']
        saved.traceId == TRACE_ID
        saved.fingerprint == new FingerprintCalculator().fingerprint(tree)

        when:
        def codec = new JsonTreePayloadCodec()
        def restored = codec.decode(codec.encode(saved.nodes))
        def singleDto = Mappers.getMapper(TraceConvert).messageTreeResponse(saved)
        def json = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(singleDto))

        then:
        restored*.parentNodeId == [null, '0000000000000001', '0000000000000002', '0000000000000003']
        json.traceId.asText() == TRACE_ID
        json.nodes[3].parentNodeId.asText() == '0000000000000003'
    }

    def '归档失败只影响 trace 域，不回滚已完成的报表统计'() {
        given:
        def reports = new InMemoryHourlyReportStore()
        def rawStore = Stub(RawTreeStore) { save(_) >> { throw new IllegalStateException('offline') } }
        def archive = new TraceArchiveAnalyzer(rawStore, Mappers.getMapper(TraceArchiveMapper), new FingerprintCalculator())
        def consumer = new RealtimeConsumer([archive, new TransactionAnalyzer(reports)])
        def tree = new MessageTree('s', 'i', 'm', 'm', null, T, [node('root', NodeKind.TRANSACTION, 'URL', null, 100)])

        when:
        def result = consumer.consume(tree)

        then:
        result.failures*.domain == ['trace']
        reports.bucket(SeriesKey.of('s', SeriesKind.TRANSACTION, 'URL', 'root'), Instant.ofEpochMilli(T)).count() == 1
    }

    def '历史 JSON 未提供父节点字段仍可读取，不伪造层级'() {
        expect:
        new JsonTreePayloadCodec().decode('[{"nodeId":"old","kind":"TRANSACTION"}]')[0].parentNodeId == null
    }

    def '外部网关入口无 rootMessageId 时，归档保留独立 traceId 且内容指纹不改写'() {
        given:
        def tree = new MessageTree('s', 'i', TRACE_ID, "${TRACE_ID}-0000000000000001",
                '', '', 'ffffffff00000001', T, [node('0000000000000001', NodeKind.TRANSACTION, 'URL', null, 1)])
        def fingerprints = new FingerprintCalculator()

        when:
        def saved = Mappers.getMapper(TraceArchiveMapper).tree(tree, fingerprints.fingerprint(tree))

        then:
        saved.traceId == TRACE_ID
        saved.rootMessageId == ''
        saved.callerNodeId == 'ffffffff00000001'
        saved.fingerprint == fingerprints.fingerprint(tree)
    }

    def '真实 Protobuf 编解码到归档行再读回，双入口 DTO 与 Tree Merge 全程无损'() {
        given:
        def orderMsgId = "${TRACE_ID}-0000000000000001"
        def payMsgId = "${TRACE_ID}-0000000000000010"
        def wireTree = com.neocat.protocol.ingest.v1.MessageTree.newBuilder()
                .setTraceId(TRACE_ID)
                .setMessageId(orderMsgId)
                .setRootMessageId(orderMsgId)
                .setServiceName('order')
                .setInstanceId('i')
                .setTreeTimestamp(T)
                .addNodes(wireNode('0000000000000001', Kind.TRANSACTION, 'URL', '', 100))
                .addNodes(wireNode('0000000000000002', Kind.TRANSACTION, 'SQL', '0000000000000001', 20))
                .addNodes(wireNode('0000000000000003', Kind.EVENT, 'business', '0000000000000002', 0))
                .addNodes(wireNode('0000000000000004', Kind.TRANSACTION, 'CALL', '0000000000000001', 30)
                        .setRemoteCall(RemoteCall.newBuilder().setDownstreamService('payment').setCallType('RPC').setStatus('0')))
                .addNodes(wireNode('0000000000000005', Kind.TRANSACTION, 'CALL', '0000000000000001', 25)
                        .setRemoteCall(RemoteCall.newBuilder().setDownstreamService('pay').setCallType('HTTP').setStatus('0')))
        def payWireTree = com.neocat.protocol.ingest.v1.MessageTree.newBuilder()
                .setTraceId(TRACE_ID)
                .setMessageId(payMsgId)
                .setRootMessageId(orderMsgId)
                .setParentMessageId(orderMsgId)
                .setCallerNodeId('0000000000000005')
                .setServiceName('pay')
                .setInstanceId('i2')
                .setTreeTimestamp(T + 5)
                .addNodes(wireNode('0000000000000010', Kind.TRANSACTION, 'URL', '', 20))
        def bytes = IngestRequest.newBuilder().setProtocolVersion('1.0')
                .addTrees(wireTree).addTrees(payWireTree).build().toByteArray()
        def domainTrees = IngestRequestMapper.toBatch(IngestRequest.parseFrom(bytes)).trees
        def domainTree = domainTrees[0]
        def payDomainTree = domainTrees[1]
        def rows = [:]
        def relations = []
        def query = Stub(RawTreeQuery) {
            insertTree(_) >> { TraceTreeRow row -> rows[row.messageId] = row }
            insertRelation(_) >> { row -> relations.add(row) }
            selectTree(_) >> { String id -> rows[id] }
            selectTreesByTraceId(_) >> { String id -> rows.values().findAll { it.traceId == id } }
            selectRelationsByTraceId(_) >> { String id -> relations.findAll { it.traceId == id } }
        }
        def rawStore = new ClickHouseRawTreeStore(query, new JsonTreePayloadCodec())
        def reports = new InMemoryHourlyReportStore()
        def archive = new TraceArchiveAnalyzer(rawStore, Mappers.getMapper(TraceArchiveMapper), new FingerprintCalculator())
        def consumer = new RealtimeConsumer([new TransactionAnalyzer(reports), new EventAnalyzer(reports), archive])

        expect:
        new TreeValidator().validateTree(domainTree).valid
        new TreeValidator().validateTree(payDomainTree).valid

        when:
        def result = consumer.consume(domainTree)
        def payResult = consumer.consume(payDomainTree)
        def singleResult = new MessageTreeQueryService(rawStore).find(orderMsgId, Instant.ofEpochMilli(T + 1000), Duration.ofDays(7))
        def paySingleResult = new MessageTreeQueryService(rawStore).find(payMsgId, Instant.ofEpochMilli(T + 1000), Duration.ofDays(7))
        def assembled = new TraceAssembler(rawStore).assemble(TRACE_ID, Instant.ofEpochMilli(T + 1000), Duration.ofDays(7))
        def convert = Mappers.getMapper(TraceConvert)
        def singleJson = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(convert.messageTreeResponse(singleResult.tree)))
        def paySingleJson = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(convert.messageTreeResponse(paySingleResult.tree)))
        def traceJson = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(convert.response(assembled)))

        then:
        !result.anyFailed()
        !payResult.anyFailed()
        rows.size() == 2
        relations.size() == 2
        singleJson.nodes.size() == 5
        singleJson.parentMessageId.asText() == ''
        singleJson.nodes*.get('parentNodeId')*.asText() == ['null', '0000000000000001', '0000000000000002', '0000000000000001', '0000000000000001']

        and: '下游单服务 MessageTree DTO 无损返回来源 parentMessageId 与入口 rootMessageId'
        paySingleJson.parentMessageId.asText() == orderMsgId
        paySingleJson.rootMessageId.asText() == orderMsgId
        paySingleJson.callerNodeId.asText() == '0000000000000005'

        and: '缺失的下游 payment 直接挂接在 CALL 事务节点 0000000000000004 下方，已到达的 pay 挂接在 0000000000000005 下方'
        def callJson = traceJson.roots[0].children.find { it.nodeId.asText() == '0000000000000004' }
        callJson.children[0].service.asText() == 'payment'
        callJson.children[0].availability.asText() == 'MISSING'
        callJson.children[0].treeRoot.asBoolean()
        def payCallJson = traceJson.roots[0].children.find { it.nodeId.asText() == '0000000000000005' }
        payCallJson.children[0].service.asText() == 'pay'
        payCallJson.children[0].availability.asText() == 'PRESENT'
        payCallJson.children[0].treeRoot.asBoolean()
        traceJson.missingTrees.asLong() == 1L

        and: 'CALL 事务也自动进入 Transaction 报表'
        reports.bucket(SeriesKey.of('order', SeriesKind.TRANSACTION, 'CALL', '0000000000000004'), Instant.ofEpochMilli(T)).count() == 1
        reports.bucket(SeriesKey.of('order', SeriesKind.TRANSACTION, 'SQL', '0000000000000002'), Instant.ofEpochMilli(T)).count() == 1
        reports.bucket(SeriesKey.of('order', SeriesKind.EVENT, 'business', '0000000000000003'), Instant.ofEpochMilli(T)).count() == 1
    }

    static Node.Builder wireNode(String id, Kind kind, String category, String parent, long duration) {
        Node.newBuilder().setNodeId(id).setKind(kind).setCategory(category).setName(id)
                .setStatus('0').setTimestamp(T).setDurationMs(duration).setParentNodeId(parent)
    }
}
