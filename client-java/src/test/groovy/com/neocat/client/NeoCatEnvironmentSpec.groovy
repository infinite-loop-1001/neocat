package com.neocat.client

import spock.lang.Specification

import java.util.concurrent.TimeUnit

class NeoCatEnvironmentSpec extends Specification {

    private static void probe(Map<String, String> variables, List<String> properties,
                              boolean enabled, String service = '', String instance = '', String mode = '') {
        def java = new File(System.getProperty('java.home'), 'bin/java').absolutePath
        def command = [java] + properties + ['-cp', System.getProperty('java.class.path'),
                                           NeoCatEnvironmentProbe.name,
                                           enabled.toString(), service, instance, mode]
        def builder = new ProcessBuilder(command as String[]).redirectErrorStream(true)
        builder.environment().keySet().removeIf { it.startsWith('NEOCAT_') || it in ['JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', '_JAVA_OPTIONS'] }
        builder.environment().putAll(variables)
        def process = builder.start()
        try {
            assert process.waitFor(10, TimeUnit.SECONDS)
            def output = process.inputStream.text
            assert process.exitValue() == 0: output
            assert output.contains('SDK_ENV_OK'): output
        } finally {
            if (process.alive) process.destroyForcibly()
        }
    }

    def "真实进程环境变量驱动首次访问懒初始化，只创建一个后台线程且不发网络请求"() {
        expect:
        probe([NEOCAT_ENDPOINT: 'http://127.0.0.1:1/api/v1/ingest',
               NEOCAT_SERVICE_NAME: 'environment-service', NEOCAT_INSTANCE_ID: 'environment-node'],
                [], true, 'environment-service', 'environment-node')
    }

    def "真实 JVM 参数优先于环境变量"() {
        expect:
        probe([NEOCAT_ENDPOINT: 'invalid environment endpoint',
               NEOCAT_SERVICE_NAME: 'environment-service', NEOCAT_INSTANCE_ID: 'environment-node'],
                ['-Dneocat.endpoint=http://127.0.0.1:1/api/v1/ingest',
                 '-Dneocat.service.name=property-service', '-Dneocat.instance.id=property-node'],
                true, 'property-service', 'property-node')
    }

    def "首次访问前 shutdown 不触发懒初始化，后续记录不复活客户端"() {
        expect:
        probe([NEOCAT_ENDPOINT: 'http://127.0.0.1:1/api/v1/ingest',
               NEOCAT_SERVICE_NAME: 'neocat', NEOCAT_INSTANCE_ID: 'node-1'],
                [], false, '', '', 'shutdown-first')
    }

    def "缺配置或非法地址时静默降级，所有静态 API 安全且不创建刷新线程 #variables"() {
        expect:
        probe(variables, [], false)

        where:
        variables << [[:], [NEOCAT_SERVICE_NAME: 'neocat'],
                      [NEOCAT_ENDPOINT: 'http://127.0.0.1:1/api/v1/ingest'],
                      [NEOCAT_ENDPOINT: 'invalid endpoint', NEOCAT_SERVICE_NAME: 'neocat']]
    }
}
