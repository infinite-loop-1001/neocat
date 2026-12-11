package com.neocat.spring

import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * JVM Heartbeat 定时采集自动装配与调度器生命周期测试（T2.3）。
 */
class NeoCatHeartbeatConfigurationSpec extends Specification {

    ApplicationContextRunner runner = new ApplicationContextRunner()

    def "默认自动装配心跳调度器，容器关闭时优雅停止"() {
        given:
        NeoCatHeartbeatScheduler captured = null

        when:
        runner.withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatHeartbeatConfiguration))
                .run { context ->
                    assert context.containsBean("neoCatHeartbeatScheduler")
                    captured = context.getBean(NeoCatHeartbeatScheduler)
                    assert !captured.isClosed()
                    def props = context.getBean(NeoCatHeartbeatProperties)
                    assert props.intervalSeconds == 60L
                    assert props.initialDelaySeconds == 5L
                }

        then:
        captured != null
        captured.isClosed()
    }

    def "neocat.heartbeat.enabled=false 时不装配调度器"() {
        expect:
        runner.withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatHeartbeatConfiguration))
                .withPropertyValues("neocat.heartbeat.enabled=false")
                .run { context ->
                    assert !context.containsBean("neoCatHeartbeatScheduler")
                }
    }

    def "配置属性非法值安全回退默认值"() {
        given:
        def props = new NeoCatHeartbeatProperties()
        props.setIntervalSeconds(0L)
        props.setInitialDelaySeconds(-10L)

        expect:
        props.intervalSeconds == NeoCatHeartbeatProperties.DEFAULT_INTERVAL_SECONDS
        props.initialDelaySeconds == 0L
    }

    def "调度器按周期执行并在采样异常时持续存活，close 后立即停止"() {
        given:
        def invocations = new AtomicInteger()
        def reached = new CountDownLatch(3)
        def scheduler = new NeoCatHeartbeatScheduler(5L, 15L, {
            if (invocations.incrementAndGet() == 1) {
                reached.countDown()
                throw new RuntimeException("transient mxbean error")
            }
            reached.countDown()
        })

        when:
        boolean completed = reached.await(2, TimeUnit.SECONDS)
        scheduler.close()
        int countAfterClose = invocations.get()
        Thread.sleep(50L)

        then:
        completed
        scheduler.isClosed()
        countAfterClose >= 3
        invocations.get() == countAfterClose
    }
}
