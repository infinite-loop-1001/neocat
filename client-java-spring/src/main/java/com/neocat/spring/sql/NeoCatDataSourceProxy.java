package com.neocat.spring.sql;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Objects;
import java.util.Set;

import javax.sql.DataSource;

import com.neocat.client.Event;
import com.neocat.client.NeoCat;
import com.neocat.client.Transaction;

/**
 * CAT 风格 JDBC 层代理工厂：包装 {@link DataSource} → {@link Connection} →
 * {@link Statement} / {@link PreparedStatement} / {@link CallableStatement}。
 *
 * <p>节点建模：
 * <ul>
 *   <li>{@code TRANSACTION("SQL", "<归一化SQL模板>")}</li>
 *   <li>子 {@code EVENT("SQL.Method", "<SQL动词>")}</li>
 *   <li>子 {@code EVENT("SQL.Database", "<脱敏库地址>")}</li>
 * </ul>
 *
 * <p>通吃 MyBatis / MyBatis-Plus / JPA / JdbcTemplate，不采 SQL 参数与库密码。
 */
public final class NeoCatDataSourceProxy {

    private static final String CATEGORY_SQL = "SQL";

    private static final String CATEGORY_SQL_METHOD = "SQL.Method";

    private static final String CATEGORY_SQL_DATABASE = "SQL.Database";

    private static final Set<String> EXECUTE_METHODS = Set.of(
            "execute", "executeQuery", "executeUpdate", "executeLargeUpdate",
            "executeBatch", "executeLargeBatch");

    private NeoCatDataSourceProxy() {
    }

    /**
     * 包装 {@link DataSource}；若已是本代理实例则直接返回，避免重复代理。
     */
    public static DataSource wrap(DataSource target) {
        Objects.requireNonNull(target, "target");
        if (isWrapped(target)) {
            return target;
        }
        return (DataSource) Proxy.newProxyInstance(
                target.getClass().getClassLoader(),
                new Class<?>[] { DataSource.class },
                new DataSourceHandler(target));
    }

    public static boolean isWrapped(Object candidate) {
        return Objects.nonNull(candidate)
                && Proxy.isProxyClass(candidate.getClass())
                && Proxy.getInvocationHandler(candidate) instanceof DataSourceHandler;
    }

    private static Connection wrapConnection(Connection target) {
        if (Objects.isNull(target)) {
            return null;
        }
        String databaseUrl = resolveDatabaseUrl(target);
        return (Connection) Proxy.newProxyInstance(
                target.getClass().getClassLoader(),
                new Class<?>[] { Connection.class },
                new ConnectionHandler(target, databaseUrl));
    }

    private static Statement wrapStatement(Statement target, String databaseUrl,
                                           String preparedNormalizedSql, Class<?> iface) {
        if (Objects.isNull(target)) {
            return null;
        }
        return (Statement) Proxy.newProxyInstance(
                target.getClass().getClassLoader(),
                new Class<?>[] { iface },
                new StatementHandler(target, databaseUrl, preparedNormalizedSql));
    }

    private static String resolveDatabaseUrl(Connection connection) {
        try {
            DatabaseMetaData meta = connection.getMetaData();
            return Objects.isNull(meta) ? "unknown" : SqlNormalizer.sanitizeJdbcUrl(meta.getURL());
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    private static Object invokeTarget(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }

    private static final class DataSourceHandler implements InvocationHandler {

        private final DataSource target;

        private DataSourceHandler(DataSource target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (Objects.equals(method.getDeclaringClass(), Object.class)) {
                return invokeTarget(target, method, args);
            }
            Object result = invokeTarget(target, method, args);
            if (Objects.equals("getConnection", method.getName()) && result instanceof Connection connection) {
                return wrapConnection(connection);
            }
            return result;
        }
    }

    private static final class ConnectionHandler implements InvocationHandler {

        private final Connection target;

        private final String databaseUrl;

        private ConnectionHandler(Connection target, String databaseUrl) {
            this.target = target;
            this.databaseUrl = databaseUrl;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (Objects.equals(method.getDeclaringClass(), Object.class)) {
                return invokeTarget(target, method, args);
            }
            Object result = invokeTarget(target, method, args);
            String name = method.getName();
            if (Objects.equals("prepareStatement", name) && result instanceof PreparedStatement ps) {
                String sql = extractSqlArg(args);
                return wrapStatement(ps, databaseUrl, SqlNormalizer.normalize(sql), PreparedStatement.class);
            }
            if (Objects.equals("prepareCall", name) && result instanceof CallableStatement cs) {
                String sql = extractSqlArg(args);
                return wrapStatement(cs, databaseUrl, SqlNormalizer.normalize(sql), CallableStatement.class);
            }
            if (Objects.equals("createStatement", name) && result instanceof Statement st) {
                return wrapStatement(st, databaseUrl, null, Statement.class);
            }
            return result;
        }

        private static String extractSqlArg(Object[] args) {
            if (Objects.nonNull(args) && args.length > 0 && args[0] instanceof String sql) {
                return sql;
            }
            return "";
        }
    }

    private static final class StatementHandler implements InvocationHandler {

        private final Statement target;

        private final String databaseUrl;

        private final String preparedNormalizedSql;

        private String lastBatchSql;

        private StatementHandler(Statement target, String databaseUrl, String preparedNormalizedSql) {
            this.target = target;
            this.databaseUrl = databaseUrl;
            this.preparedNormalizedSql = preparedNormalizedSql;
            this.lastBatchSql = null;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (Objects.equals(method.getDeclaringClass(), Object.class)) {
                return invokeTarget(target, method, args);
            }
            String methodName = method.getName();
            if (Objects.equals("addBatch", methodName) && Objects.nonNull(args)
                    && args.length > 0 && args[0] instanceof String batchSql) {
                lastBatchSql = SqlNormalizer.normalize(batchSql);
                return invokeTarget(target, method, args);
            }
            if (Objects.equals("clearBatch", methodName)) {
                lastBatchSql = null;
                return invokeTarget(target, method, args);
            }
            if (!EXECUTE_METHODS.contains(methodName)) {
                return invokeTarget(target, method, args);
            }
            String normalizedSql = resolveNormalizedSql(args);
            String sqlMethod = SqlNormalizer.extractMethod(normalizedSql);
            Transaction tx = NeoCat.newTransaction(CATEGORY_SQL, normalizedSql);
            NeoCat.logEvent(CATEGORY_SQL_METHOD, sqlMethod, Event.SUCCESS);
            NeoCat.logEvent(CATEGORY_SQL_DATABASE, databaseUrl, Event.SUCCESS);
            try {
                return invokeTarget(target, method, args);
            } catch (Throwable ex) {
                tx.setStatus(ex);
                throw ex;
            } finally {
                tx.complete();
            }
        }

        private String resolveNormalizedSql(Object[] args) {
            if (Objects.nonNull(args) && args.length > 0 && args[0] instanceof String rawSql) {
                return SqlNormalizer.normalize(rawSql);
            }
            if (Objects.nonNull(preparedNormalizedSql)) {
                return preparedNormalizedSql;
            }
            if (Objects.nonNull(lastBatchSql)) {
                return lastBatchSql;
            }
            return "BATCH_SQL";
        }
    }
}
