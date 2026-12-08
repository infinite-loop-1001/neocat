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
import com.neocat.trace.domain.tree.NodeAvailability
import com.neocat.trace.domain.tree.RawTreeStore
import com.neocat.trace.domain.tree.TraceAssembler
import com.neocat.trace.domain.tree.TraceTree
import com.neocat.trace.domain.tree.TraceTreeNode
import com.neocat.trace.domain.tree.result.AssemblyResult
import com.neocat.trace.infra.clickhouse.JsonTreePayloadCodec
import com.neocat.trace.infra.clickhouse.ClickHouseRawTreeStore
import com.neocat.trace.infra.clickhouse.RawTreeQuery
import com.neocat.trace.infra.clickhouse.row.TraceTreeRow
import org.mapstruct.factory.Mappers
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

class NestedTracePipelineSpec extends Specification {
    static final long T = Instant.parse('2026-10-28T01:01:00Z').toEpochMilli()

    static RawNode node(String id, NodeKind kind, String category, String parent, long duration = 0, String status = '0') {
        new RawNode(id, kind, category, id, status, T, duration, parent, null, null, null, null, [:])
    }

    def '多层事务 Event 独立计数一次，父耗时不扣子耗时，原始归档完整保留本地关系'() {
        given:
        def tree = new MessageTree('s', 'i', 'm', 'm', null, T, [
                node('root', NodeKind.TRANSACTION, 'URL', null, 100),
                node('sql', NodeKind.TRANSACTION, 'SQL', 'root', 30, 'ERROR'),
                node('sql-inner', NodeKind.TRANSACTION, 'SQL', 'sql', 10),
                node('event', NodeKind.EVENT, 'business', 'sql-inner')])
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
        reports.bucket(SeriesKey.of('s', SeriesKind.TRANSACTION, 'URL', 'root'), Instant.ofEpochMilli(T)).count() == 1
        reports.bucket(SeriesKey.of('s', SeriesKind.TRANSACTION, 'URL', 'root'), Instant.ofEpochMilli(T)).durationSum() == 100
        reports.bucket(SeriesKey.of('s', SeriesKind.TRANSACTION, 'SQL', 'sql-inner'), Instant.ofEpochMilli(T)).count() == 1
        reports.bucket(SeriesKey.of('s', SeriesKind.EVENT, 'business', 'event'), Instant.ofEpochMilli(T)).count() == 1
        saved.nodes*.parentNodeId == [null, 'root', 'sql', 'sql-inner']
        saved.fingerprint == new FingerprintCalculator().fingerprint(tree)

        when:
        def codec = new JsonTreePayloadCodec()
        def restored = codec.decode(codec.encode(saved.nodes))
        def root = new TraceTreeNode('m', 's', 'i', T, NodeAvailability.PRESENT, null)
        restored.each { root.addSpan(it) }
        def response = Mappers.getMapper(TraceConvert).response('m', new AssemblyResult(root, false, false))
        def json = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(response))

        then:
        restored*.parentNodeId == [null, 'root', 'sql', 'sql-inner']
        json.children[0].spans[3].parentNodeId.asText() == 'sql-inner'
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

    def '兼容无 rootMessageId 的单树上报，归档关系以自身 ID 为根，内容指纹不改写'() {
        given:
        def tree = new MessageTree('s', 'i', 'legacy', null, null, T, [node('root', NodeKind.TRANSACTION, 'URL', null, 1)])
        def fingerprints = new FingerprintCalculator()

        when:
        def saved = Mappers.getMapper(TraceArchiveMapper).tree(tree, fingerprints.fingerprint(tree))

        then:
        saved.rootMessageId == 'legacy'
        saved.fingerprint == fingerprints.fingerprint(tree)
        tree.rootMessageId == null
    }

    def '真实 Protobuf 编解码到归档行再读回并输出 Trace HTTP DTO，本地父子关系全程不丢失'() {
        given:
        def wireTree = com.neocat.protocol.ingest.v1.MessageTree.newBuilder()
                .setMessageId('wire').setRootMessageId('wire').setServiceName('order').setInstanceId('i')
                .setTreeTimestamp(T)
                .addNodes(wireNode('root', Kind.TRANSACTION, 'URL', '', 100))
                .addNodes(wireNode('sql', Kind.TRANSACTION, 'SQL', 'root', 20))
                .addNodes(wireNode('event', Kind.EVENT, 'business', 'sql', 0))
                .addNodes(wireNode('remote', Kind.REMOTE_CALL, 'RPC', 'root', 30)
                        .setRemoteCall(RemoteCall.newBuilder().setDownstreamService('payment').setCallType('RPC').setStatus('0')))
        def bytes = IngestRequest.newBuilder().setProtocolVersion('1.0').addTrees(wireTree).build().toByteArray()
        def domainTree = IngestRequestMapper.toBatch(IngestRequest.parseFrom(bytes)).trees[0]
        def rows = [:]
        def relations = []
        def query = Stub(RawTreeQuery) {
            insertTree(_) >> { TraceTreeRow row -> rows[row.messageId] = row }
            insertRelation(_) >> { row -> relations.add(row) }
            selectTree(_) >> { String id -> rows[id] }
            selectTreesByRoot(_) >> { String id -> rows.values().findAll { it.rootMessageId == id } }
            selectRelationsByRoot(_) >> { String id -> relations.findAll { it.rootMessageId == id } }
        }
        def rawStore = new ClickHouseRawTreeStore(query, new JsonTreePayloadCodec())
        def reports = new InMemoryHourlyReportStore()
        def archive = new TraceArchiveAnalyzer(rawStore, Mappers.getMapper(TraceArchiveMapper), new FingerprintCalculator())
        def consumer = new RealtimeConsumer([new TransactionAnalyzer(reports), new EventAnalyzer(reports), archive])

        expect:
        new TreeValidator().validateTree(domainTree).valid

        when:
        def result = consumer.consume(domainTree)
        def assembled = new TraceAssembler(rawStore).assemble('wire', Instant.ofEpochMilli(T + 1000), Duration.ofDays(7))
        def dto = Mappers.getMapper(TraceConvert).response('wire', assembled)
        def json = new ObjectMapper().readTree(new ObjectMapper().writeValueAsString(dto))

        then:
        !result.anyFailed()
        rows.size() == 1
        relations.size() == 1
        rawStore.findByMessageId('wire').nodes*.parentNodeId == [null, 'root', 'sql', 'root']
        json.children[0].spans*.get('parentNodeId')*.asText() == ['null', 'root', 'sql', 'root']
        json.children[0].children[0].service.asText() == 'payment'
        json.children[0].children[0].availability.asText() == 'MISSING'
        reports.bucket(SeriesKey.of('order', SeriesKind.TRANSACTION, 'SQL', 'sql'), Instant.ofEpochMilli(T)).count() == 1
        reports.bucket(SeriesKey.of('order', SeriesKind.EVENT, 'business', 'event'), Instant.ofEpochMilli(T)).count() == 1
    }

    static Node.Builder wireNode(String id, Kind kind, String category, String parent, long duration) {
        Node.newBuilder().setNodeId(id).setKind(kind).setCategory(category).setName(id)
                .setStatus('0').setTimestamp(T).setDurationMs(duration).setParentNodeId(parent)
    }
}
