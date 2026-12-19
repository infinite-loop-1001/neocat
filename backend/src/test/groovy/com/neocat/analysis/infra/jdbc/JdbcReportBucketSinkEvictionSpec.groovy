package com.neocat.analysis.infra.jdbc

import com.neocat.ingest.domain.receive.QualityType
import com.neocat.ingest.infra.JdbcQualityEventSink
import com.neocat.query.infra.datasource.JdbcClickHouseReportQuery
import spock.lang.Specification

import java.sql.Connection
import java.sql.Date
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.ResultSetMetaData
import java.sql.Timestamp
import java.time.Instant
import java.time.ZoneId
import javax.sql.DataSource

class JdbcReportBucketSinkEvictionSpec extends Specification {

    def "分钟与小时桶留存清理对带小数秒的阈值向上取整到整秒，适配 ClickHouse DateTime"() {
        given:
        def dataSource = Mock(DataSource)
        def connection = Mock(Connection)
        def statement = Mock(PreparedStatement)
        def resultSet = Mock(ResultSet)
        def metaData = Mock(ResultSetMetaData)
        def boundArgs = []

        dataSource.getConnection() >> connection
        connection.prepareStatement(_ as String) >> statement
        statement.setObject(_, _) >> { int index, Object value -> boundArgs << [index, value] }
        statement.executeQuery() >> resultSet
        resultSet.getMetaData() >> metaData
        metaData.getColumnCount() >> 1
        resultSet.next() >>> [true, false, true, false]
        resultSet.getInt(1) >> 0
        resultSet.wasNull() >> false

        def sink = new JdbcReportBucketSink(dataSource, { ZoneId.of('Asia/Shanghai') })
        def threshold = Instant.parse('2026-11-19T04:14:44.896586Z')

        when:
        sink.evictMinuteBucketsBefore(threshold)
        sink.evictHourBucketsBefore(threshold)

        then:
        boundArgs.size() == 2
        boundArgs.every { it[1] instanceof Timestamp }
        boundArgs.every { (it[1] as Timestamp).getNanos() == 0 }
        boundArgs[0][1] == Timestamp.from(Instant.parse('2026-11-19T04:14:45Z'))
        boundArgs[1][1] == Timestamp.from(Instant.parse('2026-11-19T04:14:45Z'))
    }

    def "日周月长期桶留存清理按平台时区绑定 Date 而非 Timestamp"() {
        given:
        def dataSource = Mock(DataSource)
        def connection = Mock(Connection)
        def statement = Mock(PreparedStatement)
        def resultSet = Mock(ResultSet)
        def metaData = Mock(ResultSetMetaData)
        def boundArgs = []
        def executedSqls = []

        dataSource.getConnection() >> connection
        connection.prepareStatement(_ as String) >> { String sql ->
            executedSqls << sql
            return statement
        }
        statement.setObject(_, _) >> { int index, Object value -> boundArgs << [index, value] }
        statement.executeQuery() >> resultSet
        resultSet.getMetaData() >> metaData
        metaData.getColumnCount() >> 1
        resultSet.next() >>> [true, false, true, false, true, false]
        resultSet.getInt(1) >> 0
        resultSet.wasNull() >> false

        def sink = new JdbcReportBucketSink(dataSource, { ZoneId.of('Asia/Shanghai') })
        // UTC 2025-11-18T16:30:00Z = Asia/Shanghai 2025-11-19T00:30:00+08:00
        def threshold = Instant.parse('2025-11-18T16:30:00.123456Z')

        when:
        sink.evictLongTermBucketsBefore(threshold)

        then:
        executedSqls.size() == 3
        boundArgs.size() == 3
        boundArgs.every { it[1] == Date.valueOf('2025-11-19') }
    }

    def "报表查询与质量事件写入对 DateTime 列去除小数秒"() {
        given:
        def dataSource = Mock(DataSource)
        def connection = Mock(Connection)
        def statement = Mock(PreparedStatement)
        def resultSet = Mock(ResultSet)
        def metaData = Mock(ResultSetMetaData)
        def boundTimestamps = []

        dataSource.getConnection() >> connection
        connection.prepareStatement(_ as String) >> statement
        statement.setObject(_, _) >> { int index, Object value ->
            if (value instanceof Timestamp) {
                boundTimestamps << value
            }
        }
        statement.executeQuery() >> resultSet
        statement.executeUpdate() >> 1
        resultSet.getMetaData() >> metaData
        metaData.getColumnCount() >> 1
        resultSet.next() >>> [true, false]
        resultSet.getInt(1) >> 0
        resultSet.wasNull() >> false

        def query = new JdbcClickHouseReportQuery(dataSource)
        def qualitySink = new JdbcQualityEventSink(dataSource)
        def from = Instant.parse('2026-12-19T04:10:00.123456Z')
        def to = Instant.parse('2026-12-19T04:15:00.654321Z')

        when:
        query.hasDropEvents('svc-a', from, to)
        qualitySink.record(QualityType.QUEUE_FULL, 'svc-a', 'm-1', 'full', from)

        then:
        boundTimestamps.size() == 3
        boundTimestamps.every { (it as Timestamp).getNanos() == 0 }
        boundTimestamps[0] == Timestamp.from(Instant.parse('2026-12-19T04:10:01Z'))
        boundTimestamps[1] == Timestamp.from(Instant.parse('2026-12-19T04:15:01Z'))
        boundTimestamps[2] == Timestamp.from(Instant.parse('2026-12-19T04:10:00Z'))
    }
}
