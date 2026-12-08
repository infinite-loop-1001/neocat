package com.neocat.spring

import com.neocat.client.NeoCat
import com.neocat.client.ClientConfig
import com.neocat.client.MessageSender
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.WebApplicationContextRunner
import org.springframework.web.servlet.config.annotation.InterceptorRegistry
import org.springframework.web.servlet.handler.MappedInterceptor
import spock.lang.Specification

/**
 * 自动装配只负责静态 SDK 的生命周期钩子与 MVC 拦截器，不创建 NeoCat Bean。
 */
class NeoCatWebConfigurationSpec extends Specification {

    WebApplicationContextRunner runner = new WebApplicationContextRunner()

    def "未配置端点时仍注册静态生命周期钩子与拦截器，SDK 自己降级为 no-op"() {
        expect:
        runner.withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatWebConfiguration))
                .run { context ->
                    assert context.containsBean("neoCatShutdownHook")
                    assert context.containsBean("neoCatWebInterceptor")
                    assert !context.containsBean("neoCat")
                    assert context.startupFailure == null
                }
    }

    def "Spring 自动装配不创建 NeoCat Bean"() {
        expect:
        runner.withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatWebConfiguration))
                .withPropertyValues("neocat.web.enabled=false")
                .run { context ->
                    assert context.containsBean("neoCatShutdownHook")
                    assert !context.containsBean("neoCatWebInterceptor")
                    assert !context.containsBean("neoCat")
                }
    }

    def "使用方自带拦截器时不覆盖"() {
        expect:
        runner.withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration, NeoCatWebConfiguration))
                .withBean(NeoCatWebInterceptor, {
                    new NeoCatWebInterceptor("CUSTOM", [])
                })
                .run { context ->
                    assert context.getBean(NeoCatWebInterceptor).category == "CUSTOM"
                    assert !context.containsBean("neoCat")
                }
    }

    def "关闭 Spring 上下文 flush 静态 SDK 并移除 JVM 钩子"() {
        given:
        def sent = []
        NeoCat.init(ClientConfig.builder().queueCapacity(8).serviceName('neocat').instanceId('i')
                .flushIntervalMillis(60_000).build(), { byte[] payload -> sent.add(payload) } as MessageSender)
        Thread hook

        when:
        runner.withConfiguration(AutoConfigurations.of(NeoCatSdkConfiguration)).run { context ->
            hook = context.getBean(NeoCatShutdownHook).hook
            NeoCat.logEvent('business', 'shutdown', '0')
            assert NeoCat.enabled()
        }

        then:
        !NeoCat.enabled()
        sent.size() == 1
        !Runtime.runtime.removeShutdownHook(hook)

        cleanup:
        NeoCat.shutdown(1000)
    }

    def "WebMvcConfigurer 把拦截器映射到 include 并排除白名单路径"() {
        given:
        def properties = new NeoCatWebProperties()
        def interceptor = new NeoCatWebInterceptor(properties)
        def configurer = new NeoCatWebConfiguration().neocatWebMvcConfigurer(interceptor, properties)
        def registry = new RecordingRegistry()

        when:
        configurer.addInterceptors(registry)

        then:
        def mapped = registry.all()[0]
        mapped instanceof MappedInterceptor
        mapped.getIncludePathPatterns() == ["/**"] as String[]
        mapped.getExcludePathPatterns().contains("/actuator/**")
        mapped.getInterceptor().is(interceptor)
    }

    def "include 为空时不过滤路径，仍保留白名单"() {
        given:
        def properties = new NeoCatWebProperties()
        properties.includePatterns = []
        def interceptor = new NeoCatWebInterceptor(properties)
        def configurer = new NeoCatWebConfiguration()
                .neocatWebMvcConfigurer(interceptor, properties)
        def registry = new RecordingRegistry()

        when:
        configurer.addInterceptors(registry)

        then:
        def mapped = registry.all()[0]
        mapped.getIncludePathPatterns() == null
        mapped.getExcludePathPatterns().contains("/error")
    }

    /** 暴露 protected 的 {@code getInterceptors()}，用于断言注册结果。 */
    private static final class RecordingRegistry extends InterceptorRegistry {

        List<Object> all() {
            return getInterceptors()
        }
    }
}
