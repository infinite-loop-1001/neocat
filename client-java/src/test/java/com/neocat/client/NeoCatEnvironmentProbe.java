package com.neocat.client;

import java.lang.reflect.Field;
import java.util.Objects;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.google.common.collect.Lists;

/**
 * 子 JVM 离线探针：实际读取环境变量/JVM 参数，但绝不向 endpoint 发送网络请求。
 */
public final class NeoCatEnvironmentProbe {

    private NeoCatEnvironmentProbe() {
    }

    public static void main(String[] args) throws ReflectiveOperationException, InterruptedException {
        boolean expectedEnabled = Boolean.parseBoolean(args[0]);
        try {
            if (args.length > 3 && Objects.equals(args[3], "shutdown-first")) {
                NeoCat.shutdown(0);
            }
            verifyConcurrentAccess(expectedEnabled);
            if (NeoCat.enabled() != expectedEnabled) {
                throw new AssertionError("Unexpected SDK enabled state");
            }
            Field field = NeoCat.class.getDeclaredField("core");
            field.setAccessible(true);
            Object client = field.get(null);
            if (expectedEnabled) {
                assertField(client, "serviceName", args[1]);
                assertField(client, "instanceId", args[2]);
            } else {
                // 降级路径必须覆盖所有记录类型，包括返回非 null 句柄的异步完成路径。
                NeoCat.newTransaction("URL", "disabled").complete();
                NeoCat.newRemoteCall("service", "RPC", "disabled").complete();
                NeoCat.logEvent("business", "disabled", "0");
                NeoCat.logMetric("disabled", 1d, null);
                NeoCat.logHeartbeat(null);
                NeoCat.logJvmHeartbeat();
                NeoCat.attachTrace("root", "parent");
                NeoCat.clearTrace();
                if (!NeoCat.awaitFlush(0) || NeoCat.dropped() != 0 || NeoCat.sentBatches() != 0) {
                    throw new AssertionError("Disabled SDK must remain no-op");
                }
            }
            long flushers = Thread.getAllStackTraces().keySet().stream()
                    .filter(thread -> Objects.equals(thread.getName(), "neocat-flush") && thread.isAlive())
                    .count();
            if (flushers != (expectedEnabled ? 1 : 0)) {
                throw new AssertionError("Unexpected flusher count: " + flushers);
            }
            System.out.println("SDK_ENV_OK");
        } finally {
            NeoCat.shutdown(1000);
        }
    }

    private static void verifyConcurrentAccess(boolean expectedEnabled) throws InterruptedException {
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(16);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<Thread> threads = Lists.newArrayList();
        for (int i = 0; i < 16; i++) {
            Thread thread = new Thread(() -> {
                try {
                    if (!start.await(5, TimeUnit.SECONDS) || NeoCat.enabled() != expectedEnabled) {
                        throw new AssertionError("Concurrent initialization state mismatch");
                    }
                } catch (Throwable error) {
                    failure.compareAndSet(null, error);
                } finally {
                    finished.countDown();
                }
            });
            threads.add(thread);
            thread.start();
        }
        start.countDown();
        if (!finished.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Concurrent initialization timed out");
        }
        for (Thread thread : threads) {
            thread.join(1000);
        }
        if (Objects.nonNull(failure.get())) {
            throw new AssertionError("Concurrent initialization failed", failure.get());
        }
    }

    private static void assertField(Object target, String name, String expected)
            throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        if (!Objects.equals(field.get(target), expected)) {
            throw new AssertionError("Unexpected " + name);
        }
    }
}
