package com.neocat.trace.infra.clickhouse;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.Objects;
import javax.sql.DataSource;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * ClickHouse JDBC 0.6.x 时间参数适配包装器。
 *
 * <p>Spring {@code JdbcTemplate} 在未指定 SQL 类型时对 {@link Timestamp}、{@link Date}、{@link Time}
 * 调用 2 参 {@link PreparedStatement#setObject(int, Object)}；而 {@code clickhouse-jdbc 0.6.5} 的
 * {@code SqlBasedPreparedStatement#setObject(int, Object)} 会落入 {@code ClickHouseValues.convertToSqlExpression}，
 * 对 {@code java.sql.*} 时间类型漏加单引号导致 ClickHouse 语法错误（Code 62）。
 *
 * <p>本包装器仅将 2 参 {@code setObject} 中的 {@code Timestamp / Date / Time} 转发到对应的强类型
 * {@code setTimestamp / setDate / setTime}，其余调用透传，不改变任何业务 SQL 与数据源行为。
 */
final class ClickHouseTemporalBindingDataSource extends DelegatingDataSource implements DisposableBean {

    ClickHouseTemporalBindingDataSource(DataSource targetDataSource) {
        super(targetDataSource);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrapConnection(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrapConnection(super.getConnection(username, password));
    }

    @Override
    public void destroy() throws Exception {
        DataSource target = getTargetDataSource();
        if (target instanceof AutoCloseable closeable) {
            closeable.close();
        }
    }

    private static Connection wrapConnection(Connection connection) {
        if (Objects.isNull(connection)) {
            return null;
        }
        return (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class},
                new ConnectionHandler(connection));
    }

    private static PreparedStatement wrapPreparedStatement(PreparedStatement statement) {
        if (Objects.isNull(statement)) {
            return null;
        }
        return (PreparedStatement) Proxy.newProxyInstance(
                PreparedStatement.class.getClassLoader(),
                new Class<?>[] {PreparedStatement.class},
                new PreparedStatementHandler(statement));
    }

    private static final class ConnectionHandler implements InvocationHandler {

        private final Connection target;

        private ConnectionHandler(Connection target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Object result = invokeTarget(target, method, args);
            if (Objects.equals("prepareStatement", method.getName()) && result instanceof PreparedStatement ps) {
                return wrapPreparedStatement(ps);
            }
            return result;
        }
    }

    private static final class PreparedStatementHandler implements InvocationHandler {

        private final PreparedStatement target;

        private PreparedStatementHandler(PreparedStatement target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (Objects.equals("setObject", method.getName())
                    && Objects.nonNull(args)
                    && args.length == 2
                    && args[0] instanceof Integer index) {
                Object value = args[1];
                if (value instanceof Timestamp timestamp) {
                    target.setTimestamp(index, timestamp);
                    return null;
                }
                if (value instanceof Date date) {
                    target.setDate(index, date);
                    return null;
                }
                if (value instanceof Time time) {
                    target.setTime(index, time);
                    return null;
                }
            }
            return invokeTarget(target, method, args);
        }
    }

    private static Object invokeTarget(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }
}
