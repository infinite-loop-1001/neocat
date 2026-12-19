package com.neocat.trace.infra.clickhouse

import org.springframework.jdbc.core.JdbcTemplate
import spock.lang.Specification

import javax.sql.DataSource
import java.sql.Connection
import java.sql.Date
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Time
import java.sql.Timestamp
import java.time.Instant

class ClickHouseTemporalBindingDataSourceSpec extends Specification {

    def "将 JdbcTemplate 的 setObject(Timestamp/Date/Time) 转为强类型 setTimestamp/setDate/setTime，其余参数透传"() {
        given:
        def rawDs = Mock(DataSource)
        def connection = Mock(Connection)
        def statement = Mock(PreparedStatement)
        def resultSet = Mock(ResultSet)
        rawDs.getConnection() >> connection
        connection.prepareStatement(_ as String) >> statement
        statement.executeQuery() >> resultSet
        resultSet.next() >> false

        def wrapped = new ClickHouseTemporalBindingDataSource(rawDs)
        def jdbc = new JdbcTemplate(wrapped)
        def ts = Timestamp.from(Instant.parse('2026-12-19T00:00:00Z'))
        def date = Date.valueOf('2026-12-19')
        def time = Time.valueOf('12:34:56')

        when:
        jdbc.query('SELECT 1 WHERE a >= ? AND b = ? AND c = ? AND d = ?',
                (rs, rowNum) -> 1, ts, date, time, 'svc-a')

        then:
        1 * statement.setTimestamp(1, ts)
        1 * statement.setDate(2, date)
        1 * statement.setTime(3, time)
        1 * statement.setString(4, 'svc-a')
        0 * statement.setObject(1, _)
        0 * statement.setObject(2, _)
        0 * statement.setObject(3, _)
    }
}
