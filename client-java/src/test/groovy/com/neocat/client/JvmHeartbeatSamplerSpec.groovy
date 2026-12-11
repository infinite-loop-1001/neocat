package com.neocat.client

import spock.lang.Specification
import java.lang.management.*

class JvmHeartbeatSamplerSpec extends Specification {
    def "缺失不是零，负数不可用，手动可上报 Full GC"() {
        when:
        def hb = JvmHeartbeatSampler.payload([gcCount: '0', youngUsed: '12', metaspaceMax: '-1', fullGcCount: '3', heapMax: 'bad'])
        then:
        hb.presenceAware
        hb.hasGcCount() && hb.gcCount == 0
        hb.hasYoungUsedBytes() && hb.youngUsedBytes == 12
        hb.hasFullGcCount() && hb.fullGcCount == 3
        !hb.hasHeapUsedBytes()
        !hb.hasMetaspaceMaxBytes()
        !hb.hasHeapMaxBytes()
    }

    def "池和收集器不能识别时缺失；元空间无上限不填零，old 不等于 full"() {
        given:
        def memory = Stub(MemoryMXBean) { getHeapMemoryUsage() >> new MemoryUsage(0, 10, 20, 30) }
        def threads = Stub(ThreadMXBean) { getThreadCount() >> 4 }
        def pool = Stub(MemoryPoolMXBean) {
            getName() >> 'Metaspace'; isValid() >> true; getUsage() >> new MemoryUsage(0, 8, 10, -1)
        }
        def collector = Stub(GarbageCollectorMXBean) {
            getName() >> 'G1 Old Generation'; getCollectionCount() >> 0; getCollectionTime() >> 0
        }
        when:
        def result = JvmHeartbeatSampler.sample(memory, threads, [pool], [collector])
        then:
        result.heapUsed == '10'
        result.metaspaceUsed == '8'
        !result.containsKey('metaspaceMax')
        result.oldGcCount == '0'
        !result.containsKey('fullGcCount')
        JvmHeartbeatSampler.partition('unknown') == null
        JvmHeartbeatSampler.partition(null) == null
        JvmHeartbeatSampler.collectorKind('ZGC Cycles') == null
        JvmHeartbeatSampler.collectorKind(null) == null
    }

    def "识别分代 ZGC、单代 ZGC 与 Shenandoah 的内存池及 STW 停顿收集器"() {
        expect:
        JvmHeartbeatSampler.partition('ZGC Young Generation') == 'young'
        JvmHeartbeatSampler.partition('ZGC Old Generation') == 'old'
        JvmHeartbeatSampler.partition('ZHeap') == 'old'
        JvmHeartbeatSampler.partition('Shenandoah') == 'old'

        JvmHeartbeatSampler.collectorKind('ZGC Minor Pauses') == 'young'
        JvmHeartbeatSampler.collectorKind('ZGC Major Pauses') == 'old'
        JvmHeartbeatSampler.collectorKind('ZGC Pauses') == 'old'
        JvmHeartbeatSampler.collectorKind('Shenandoah Pauses') == 'old'

        and: "并发周期收集器不重复叠入 STW 停顿统计"
        JvmHeartbeatSampler.collectorKind('ZGC Minor Cycles') == null
        JvmHeartbeatSampler.collectorKind('ZGC Major Cycles') == null
        JvmHeartbeatSampler.collectorKind('Shenandoah Cycles') == null
    }

    def "分代 ZGC 采样结果正确区分 young 与 old 内存及停顿计数"() {
        given:
        def memory = Stub(MemoryMXBean) { getHeapMemoryUsage() >> new MemoryUsage(0, 500, 800, 1000) }
        def threads = Stub(ThreadMXBean) { getThreadCount() >> 12 }
        def youngPool = Stub(MemoryPoolMXBean) {
            getName() >> 'ZGC Young Generation'; isValid() >> true; getUsage() >> new MemoryUsage(0, 100, 200, 400)
        }
        def oldPool = Stub(MemoryPoolMXBean) {
            getName() >> 'ZGC Old Generation'; isValid() >> true; getUsage() >> new MemoryUsage(0, 400, 600, 600)
        }
        def minorPauses = Stub(GarbageCollectorMXBean) {
            getName() >> 'ZGC Minor Pauses'; getCollectionCount() >> 5; getCollectionTime() >> 3
        }
        def majorPauses = Stub(GarbageCollectorMXBean) {
            getName() >> 'ZGC Major Pauses'; getCollectionCount() >> 2; getCollectionTime() >> 4
        }
        def minorCycles = Stub(GarbageCollectorMXBean) {
            getName() >> 'ZGC Minor Cycles'; getCollectionCount() >> 5; getCollectionTime() >> 90
        }

        when:
        def result = JvmHeartbeatSampler.sample(memory, threads, [youngPool, oldPool],
                [minorPauses, majorPauses, minorCycles])

        then:
        result.youngUsed == '100'
        result.oldUsed == '400'
        result.youngGcCount == '5'
        result.youngGcTime == '3'
        result.oldGcCount == '2'
        result.oldGcTime == '4'
    }
}
