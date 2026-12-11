package com.neocat.spring.redis;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import com.neocat.client.NeoCat;
import com.neocat.client.Transaction;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.util.ClassUtils;

/**
 * Spring Data Redis 代理工厂：包装 {@link RedisConnectionFactory} 与 {@link RedisConnection}
 * （含 {@code stringCommands()} / {@code hashCommands()} 等 3.x 命令子视图）。
 *
 * <p>节点建模：{@code TRANSACTION("CACHE", "Redis.<CMD>")}，自动命中后端 {@code SLOW_CACHE}；
 * 严禁把完整 Key 放入节点名，也不采集任何缓存 Value。
 */
public final class NeoCatRedisProxy {

    private static final String CATEGORY_CACHE = "CACHE";

    private static final String REDIS_CONNECTION_PACKAGE = "org.springframework.data.redis.connection";

    private static final Set<String> NON_COMMAND_METHODS = Set.of(
            "close", "isClosed", "isPipelined", "isQueueing",
            "getNativeConnection", "getSubscription", "isSubscribed",
            "openPipeline", "closePipeline", "getSentinelConnection");

    private NeoCatRedisProxy() {
    }

    public static RedisConnectionFactory wrap(RedisConnectionFactory target) {
        Objects.requireNonNull(target, "target");
        if (isWrapped(target)) {
            return target;
        }
        Class<?>[] interfaces = resolveInterfaces(target, RedisConnectionFactory.class);
        return (RedisConnectionFactory) Proxy.newProxyInstance(
                target.getClass().getClassLoader(),
                interfaces,
                new FactoryHandler(target));
    }

    public static boolean isWrapped(Object candidate) {
        return Objects.nonNull(candidate)
                && Proxy.isProxyClass(candidate.getClass())
                && Proxy.getInvocationHandler(candidate) instanceof FactoryHandler;
    }

    private static RedisConnection wrapConnection(RedisConnection target) {
        if (Objects.isNull(target)) {
            return null;
        }
        Class<?> primary = target instanceof RedisClusterConnection
                ? RedisClusterConnection.class : RedisConnection.class;
        Class<?>[] interfaces = resolveInterfaces(target, primary);
        return (RedisConnection) Proxy.newProxyInstance(
                target.getClass().getClassLoader(),
                interfaces,
                new CommandHandler(target));
    }

    private static Object wrapSubCommands(Object target, Class<?> returnType) {
        if (Objects.isNull(target)) {
            return null;
        }
        return Proxy.newProxyInstance(
                target.getClass().getClassLoader(),
                new Class<?>[] { returnType },
                new CommandHandler(target));
    }

    private static Class<?>[] resolveInterfaces(Object target, Class<?> fallback) {
        Class<?>[] all = ClassUtils.getAllInterfacesForClass(target.getClass(), target.getClass().getClassLoader());
        if (all.length == 0) {
            return new Class<?>[] { fallback };
        }
        return all;
    }

    private static Object invokeTarget(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException();
        }
    }

    private static String resolveCommandName(Method method, Object[] args) {
        if (Objects.equals("execute", method.getName())
                && Objects.nonNull(args) && args.length > 0 && args[0] instanceof String raw
                && !raw.isBlank()) {
            return raw.trim().toUpperCase(Locale.ROOT);
        }
        return method.getName().toUpperCase(Locale.ROOT);
    }

    private static boolean isSubCommandsAccessor(Method method) {
        if (method.getParameterCount() != 0) {
            return false;
        }
        Class<?> returnType = method.getReturnType();
        if (!returnType.isInterface()) {
            return false;
        }
        Package pkg = returnType.getPackage();
        return Objects.nonNull(pkg)
                && pkg.getName().startsWith(REDIS_CONNECTION_PACKAGE)
                && returnType.getSimpleName().endsWith("Commands");
    }

    private static final class FactoryHandler implements InvocationHandler {

        private final RedisConnectionFactory target;

        private FactoryHandler(RedisConnectionFactory target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (Objects.equals(method.getDeclaringClass(), Object.class)) {
                return invokeTarget(target, method, args);
            }
            Object result = invokeTarget(target, method, args);
            String name = method.getName();
            if ((Objects.equals("getConnection", name) || Objects.equals("getClusterConnection", name))
                    && result instanceof RedisConnection connection) {
                return wrapConnection(connection);
            }
            return result;
        }
    }

    private static final class CommandHandler implements InvocationHandler {

        private final Object target;

        private CommandHandler(Object target) {
            this.target = target;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            if (Objects.equals(method.getDeclaringClass(), Object.class)) {
                return invokeTarget(target, method, args);
            }
            if (NON_COMMAND_METHODS.contains(method.getName())) {
                return invokeTarget(target, method, args);
            }
            if (isSubCommandsAccessor(method)) {
                Object subCommands = invokeTarget(target, method, args);
                return wrapSubCommands(subCommands, method.getReturnType());
            }
            String command = resolveCommandName(method, args);
            Transaction tx = NeoCat.newTransaction(CATEGORY_CACHE, "Redis." + command);
            try {
                return invokeTarget(target, method, args);
            } catch (Throwable ex) {
                tx.setStatus(ex);
                throw ex;
            } finally {
                tx.complete();
            }
        }
    }
}
