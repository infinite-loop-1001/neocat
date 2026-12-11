package com.neocat.spring.sql

import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import com.neocat.client.Transaction
import com.neocat.spring.NeoCatSdkConfiguration
import com.neocat.spring.TestIngestDecoder
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification

import javax.sql.DataSource
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Statement
import java.util.concurrent.CopyOnWriteArrayList

/**
 * MySQL / SQL 自动插桩测试（T3.4，CAT 方案）。
 */
class NeoCatSqlSpec extends Specification {

    List<byte[]> payloads

    def setup() {
        payloads = new CopyOnWriteArrayList<>()
        def config = ClientConfig.builder().queueCapacity(1000).batchSize(1).flushIntervalMillis(20L).build()
        NeoCat.init(config, "order-service", "10.0.0.8", { byte[] p -> payloads << p } as MessageSender)
    }

    def cleanup() {
        NeoCat.clearTrace()
        NeoCat.shutdown(300)
    }

    private List<Object> trees() {
        NeoCat.awaitFlush(2000)
        return TestIngestDecoder.parseTrees(payloads)
    }

    // ── SQL 归一化与脱敏 ──────────────────────────────────────

    def "SqlNormalizer 归一化字面量、折叠 IN 列表、去注释并保留标识符数字"() {
        expect:
        SqlNormalizer.normalize(raw) == expected

        where:
        raw << [
                "SELECT * FROM order_v2 WHERE id = 12345 AND status = 'PAID'",
                "/* trace */ SELECT name FROM `users_1` WHERE id IN (1, 2, 3, 4) -- tail comment",
                "INSERT INTO t1(code, amount) VALUES ('O''Reilly', 99.95)",
                "SELECT * FROM orders WHERE id IN (?, ?, ?)",
                "   "
        ]
        expected << [
                "SELECT * FROM order_v2 WHERE id = ? AND status = ?",
                "SELECT name FROM `users_1` WHERE id IN (?)",
                "INSERT INTO t1(code, amount) VALUES (?, ?)",
                "SELECT * FROM orders WHERE id IN (?)",
                "UNKNOWN_SQL"
        ]
    }

    def "SqlNormalizer 提取动词并脱敏 JDBC URL 凭据与查询参数"() {
        expect:
        SqlNormalizer.extractMethod("select * from orders") == "SELECT"
        SqlNormalizer.extractMethod("INSERT INTO orders VALUES (?)") == "INSERT"
        SqlNormalizer.sanitizeJdbcUrl("jdbc:mysql://root:s3cr3t@10.0.0.10:3306/orders?useSSL=false&password=abc") ==
                "jdbc:mysql://10.0.0.10:3306/orders"
    }

    // ── CAT 模型 JDBC 代理 ───────────────────────────────────

    def "PreparedStatement 执行按 CAT 模型产生 SQL 事务与 SQL.Method / SQL.Database 子事件，不采参数值"() {
        given:
        def rs = Stub(ResultSet)
        def ps = Stub(PreparedStatement) {
            executeQuery() >> rs
        }
        def meta = Stub(DatabaseMetaData) {
            getURL() >> "jdbc:mysql://admin:secret@10.0.0.10:3306/orders?useUnicode=true"
        }
        def conn = Stub(Connection) {
            getMetaData() >> meta
            prepareStatement(_ as String) >> ps
        }
        def rawDs = Stub(DataSource) {
            getConnection() >> conn
        }
        def wrapped = NeoCatDataSourceProxy.wrap(rawDs)

        when:
        def c = wrapped.getConnection()
        def stmt = c.prepareStatement("SELECT * FROM orders WHERE user_id = ? AND status = 'PAID'")
        stmt.setString(1, "secret-user-param-999")
        def result = stmt.executeQuery()

        then:
        result.is(rs)
        def list = trees()
        list.size() == 1
        def nodes = list[0].nodesList
        nodes.size() == 3

        nodes[0].kind == TestIngestDecoder.kind('TRANSACTION')
        nodes[0].category == "SQL"
        nodes[0].name == "SELECT * FROM orders WHERE user_id = ? AND status = ?"
        nodes[0].status == Transaction.SUCCESS

        nodes[1].kind == TestIngestDecoder.kind('EVENT')
        nodes[1].category == "SQL.Method"
        nodes[1].name == "SELECT"
        nodes[1].parentNodeId == nodes[0].nodeId

        nodes[2].kind == TestIngestDecoder.kind('EVENT')
        nodes[2].category == "SQL.Database"
        nodes[2].name == "jdbc:mysql://10.0.0.10:3306/orders"
        nodes[2].parentNodeId == nodes[0].nodeId

        and: "不泄露任何 SQL 参数或数据库密码"
        !list[0].toString().contains("secret-user-param-999")
        !list[0].toString().contains("admin:secret")
    }

    def "SQL 执行异常记录异常栈并原样重抛，Statement 批处理同样记录"() {
        given:
        def stmt = Stub(Statement) {
            executeUpdate(_ as String) >> { throw new SQLException("deadlock found") }
            executeBatch() >> ([1, 1] as int[])
        }
        def conn = Stub(Connection) {
            createStatement() >> stmt
        }
        def wrapped = NeoCatDataSourceProxy.wrap(Stub(DataSource) { getConnection() >> conn })

        when:
        def st = wrapped.getConnection().createStatement()
        try {
            st.executeUpdate("UPDATE orders SET status = 'CLOSED' WHERE id = 77")
        } catch (SQLException ignored) {
            // 预期重抛
        }
        st.addBatch("DELETE FROM orders WHERE id = 88")
        st.executeBatch()

        then:
        def list = trees()
        list.size() == 2
        list[0].getNodes(0).status == Transaction.FAILURE
        list[0].getNodes(0).exception.exceptionName == SQLException.name
        list[0].getNodes(0).name == "UPDATE orders SET status = ? WHERE id = ?"
        list[1].getNodes(0).status == Transaction.SUCCESS
        list[1].getNodes(0).name == "DELETE FROM orders WHERE id = ?"
        list[1].getNodes(1).name == "DELETE"
    }

    def "自动装配默认包装 DataSource，关闭开关后不包装"() {
        given:
        def runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatSqlConfiguration))
                .withBean(DataSource, { Stub(DataSource) })

        expect:
        runner.run { context ->
            assert NeoCatDataSourceProxy.isWrapped(context.getBean(DataSource))
        }
        runner.withPropertyValues("neocat.instrumentation.sql.enabled=false").run { context ->
            assert !NeoCatDataSourceProxy.isWrapped(context.getBean(DataSource))
        }
    }
}
