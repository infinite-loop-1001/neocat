package com.neocat.spring.logging

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import com.neocat.client.NeoCat
import com.neocat.client.Transaction
import com.neocat.spring.NeoCatSdkConfiguration
import com.neocat.spring.TestIngestDecoder
import org.apache.logging.log4j.Level as Log4jLevel
import org.apache.logging.log4j.core.impl.Log4jLogEvent
import org.apache.logging.log4j.message.SimpleMessage
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Logback 与 Log4j2 错误日志自动采集及双重防递归守卫测试（T3.8）。
 */
class NeoCatLoggingSpec extends Specification {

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

    // ── Logback Appender ─────────────────────────────────────

    def "Logback 采集带异常和纯文本 ERROR 日志，忽略 WARN/INFO 与 com.neocat.*，绝不用动态原文当 Name"() {
        given:
        def context = new LoggerContext()
        def props = new NeoCatLoggingProperties()
        props.setExcludeLoggers(["com.neocat", "com.noisy.thirdparty"])
        def installer = new NeoCatLogbackInstaller(context, props)
        Logger bizLogger = context.getLogger("com.biz.OrderService")
        Logger sdkLogger = context.getLogger("com.neocat.client.NeoCatClient")
        Logger excludedLogger = context.getLogger("com.noisy.thirdparty.Pool")

        when:
        bizLogger.info("normal info")
        bizLogger.warn("normal warn")
        sdkLogger.error("sdk internal warning should never recurse")
        excludedLogger.error("excluded logger error")
        bizLogger.error("下单失败 orderId=99881", new IllegalStateException("inventory empty"))
        bizLogger.error("纯文本告警 orderId=77665 余额不足")

        then:
        installer.isInstalled()
        !NeoCatErrorLogSupport.isInsideAppender()
        def list = trees()
        list.size() == 2

        and: "带 Throwable 的日志：Name=异常类名，带 ExceptionInfo 与 tags"
        def withEx = list[0].getNodes(0)
        withEx.kind == TestIngestDecoder.kind('EVENT')
        withEx.category == "Error"
        withEx.name == IllegalStateException.name
        withEx.status == Transaction.FAILURE
        withEx.hasException()
        withEx.exception.exceptionName == IllegalStateException.name
        withEx.tagsMap["logger"] == "com.biz.OrderService"
        withEx.tagsMap["log.message"] == "下单失败 orderId=99881"

        and: "纯文本 log.error：Name=loggerName，动态原文仅放 tags 防高基数"
        def textOnly = list[1].getNodes(0)
        textOnly.kind == TestIngestDecoder.kind('EVENT')
        textOnly.category == "Error"
        textOnly.name == "com.biz.OrderService"
        textOnly.status == Transaction.FAILURE
        !textOnly.hasException()
        textOnly.tagsMap["logger"] == "com.biz.OrderService"
        textOnly.tagsMap["log.message"] == "纯文本告警 orderId=77665 余额不足"
        textOnly.tagsMap["error.message"] == "纯文本告警 orderId=77665 余额不足"

        cleanup:
        installer.close()
        context.stop()
    }

    def "Logback 重入防卫：采集过程中再次触发 log.error 不死循环且 finally 彻底清理 ThreadLocal"() {
        given:
        def context = new LoggerContext()
        def installer = new NeoCatLogbackInstaller(context, new NeoCatLoggingProperties())
        Logger bizLogger = context.getLogger("com.biz.RecursiveService")
        int reentrantAttempts = 0
        // 当进入 NeoCat Appender 内部序列化 ExceptionInfo 时再次触发 log.error，验证重入守卫拦截
        Throwable recursiveEx = new RuntimeException("boom") {
            @Override
            String getMessage() {
                if (NeoCatErrorLogSupport.isInsideAppender()) {
                    reentrantAttempts++
                    bizLogger.error("re-entrant error inside appender")
                }
                return "boom"
            }
        }

        when:
        bizLogger.error("outer error", recursiveEx)

        then: "确实发生了内部重入尝试，但只采集外层 1 条，内层被守卫拦下且 ThreadLocal 已 remove"
        reentrantAttempts >= 1
        !NeoCatErrorLogSupport.isInsideAppender()
        def list = trees()
        list.size() == 1
        list[0].getNodes(0).tagsMap["log.message"] == "outer error"

        cleanup:
        installer.close()
        context.stop()
    }

    // ── Log4j2 Appender ──────────────────────────────────────

    def "Log4j2 仅采集 ERROR/FATAL，免疫 com.neocat.* 并按统一模型记录"() {
        given:
        def appender = new NeoCatLog4j2Appender(new NeoCatLoggingProperties())
        appender.start()

        when:
        appender.append(Log4jLogEvent.newBuilder()
                .setLoggerName("com.biz.PayService")
                .setLevel(Log4jLevel.WARN)
                .setMessage(new SimpleMessage("ignored warn"))
                .build())
        appender.append(Log4jLogEvent.newBuilder()
                .setLoggerName("com.neocat.spring.logging.Internal")
                .setLevel(Log4jLevel.ERROR)
                .setMessage(new SimpleMessage("ignored internal"))
                .build())
        appender.append(Log4jLogEvent.newBuilder()
                .setLoggerName("com.biz.PayService")
                .setLevel(Log4jLevel.ERROR)
                .setMessage(new SimpleMessage("扣款超时"))
                .setThrown(new IllegalArgumentException("bad channel"))
                .build())
        appender.append(Log4jLogEvent.newBuilder()
                .setLoggerName("com.biz.PayService")
                .setLevel(Log4jLevel.FATAL)
                .setMessage(new SimpleMessage("致命配置错误"))
                .build())

        then:
        !NeoCatErrorLogSupport.isInsideAppender()
        def list = trees()
        list.size() == 2
        list[0].getNodes(0).name == IllegalArgumentException.name
        list[0].getNodes(0).hasException()
        list[0].getNodes(0).tagsMap["log.message"] == "扣款超时"
        list[1].getNodes(0).name == "com.biz.PayService"
        list[1].getNodes(0).tagsMap["log.message"] == "致命配置错误"

        cleanup:
        appender.stop()
    }

    def "Logback 与 Log4j2 自动装配遵守 neocat.instrumentation.logging.enabled 开关"() {
        given:
        def runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        NeoCatSdkConfiguration, NeoCatLogbackConfiguration, NeoCatLog4j2Configuration))

        expect:
        runner.run { context ->
            assert context.containsBean("neoCatLogbackInstaller")
            assert context.containsBean("neoCatLog4j2Installer")
        }
        runner.withPropertyValues("neocat.instrumentation.logging.enabled=false").run { context ->
            assert !context.containsBean("neoCatLogbackInstaller")
            assert !context.containsBean("neoCatLog4j2Installer")
        }
    }
}
