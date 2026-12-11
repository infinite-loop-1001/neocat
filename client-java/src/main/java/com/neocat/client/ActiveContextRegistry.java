package com.neocat.client;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 活动 {@link TraceContext} 的弱引用并发注册表（零三方依赖，替代 Guava {@code MapMaker.weakKeys()}）。
 *
 * <p>基于对象标识（{@link System#identityHashCode} + 身份相等）索引，不会阻止已退出线程或
 * 已丢弃异步句柄关联的上下文被 GC 回收；每次增删与快照遍历时自动清理已入队的过期弱引用。
 */
final class ActiveContextRegistry {

    private final ConcurrentHashMap<WeakKey, Boolean> entries;

    private final ReferenceQueue<TraceContext> queue;

    ActiveContextRegistry() {
        this.entries = new ConcurrentHashMap<>();
        this.queue = new ReferenceQueue<>();
    }

    void add(TraceContext context) {
        if (Objects.isNull(context)) {
            return;
        }
        expungeStaleEntries();
        entries.putIfAbsent(new WeakKey(context, queue), Boolean.TRUE);
    }

    boolean remove(TraceContext context) {
        if (Objects.isNull(context)) {
            return false;
        }
        expungeStaleEntries();
        return Objects.nonNull(entries.remove(new WeakKey(context)));
    }

    List<TraceContext> snapshot() {
        expungeStaleEntries();
        List<TraceContext> live = new ArrayList<>(entries.size());
        for (WeakKey key : entries.keySet()) {
            TraceContext context = key.get();
            if (Objects.nonNull(context)) {
                live.add(context);
            }
        }
        return live;
    }

    boolean isEmpty() {
        expungeStaleEntries();
        return entries.isEmpty();
    }

    int rawSizeForTest() {
        expungeStaleEntries();
        return entries.size();
    }

    private void expungeStaleEntries() {
        Reference<? extends TraceContext> ref;
        while (Objects.nonNull(ref = queue.poll())) {
            entries.remove(ref);
        }
    }

    private static final class WeakKey extends WeakReference<TraceContext> {

        private final int identityHash;

        WeakKey(TraceContext referent) {
            super(referent);
            this.identityHash = System.identityHashCode(referent);
        }

        WeakKey(TraceContext referent, ReferenceQueue<TraceContext> queue) {
            super(referent, queue);
            this.identityHash = System.identityHashCode(referent);
        }

        @Override
        public int hashCode() {
            return identityHash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof WeakKey candidate)) {
                return false;
            }
            TraceContext self = get();
            return Objects.nonNull(self) && Objects.equals(self, candidate.get());
        }
    }
}
