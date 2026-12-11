package com.neocat.client

import spock.lang.Specification

import java.util.function.Function

class ClientEnvironmentSpec extends Specification {

    private static ClientConfig read(Map properties, Map variables) {
        new ClientEnvironment({ properties[it] } as Function, { variables[it] } as Function).read()
    }

    def "SDK 环境变量覆盖全部运行配置"() {
        when:
        def config = read([:], [
                NEOCAT_ENDPOINT: 'http://neocat.example/api/v1/ingest',
                NEOCAT_SERVICE_NAME: 'neocat', NEOCAT_INSTANCE_ID: 'node-1', NEOCAT_TOKEN: 'secret',
                NEOCAT_QUEUE_CAPACITY: '123', NEOCAT_BATCH_SIZE: '7', NEOCAT_MAX_NODES_PER_TREE: '345',
                NEOCAT_MAX_BATCH_BYTES: '524288', NEOCAT_GZIP_THRESHOLD_BYTES: '32768',
                NEOCAT_FLUSH_INTERVAL_MILLIS: '50', NEOCAT_SEND_TIMEOUT_MILLIS: '200'])

        then:
        config.endpoint() == 'http://neocat.example/api/v1/ingest'
        config.serviceName() == 'neocat'
        config.instanceId() == 'node-1'
        config.token() == 'secret'
        config.queueCapacity() == 123
        config.maxNodesPerTree() == 345
        config.batchSize() == 7
        config.maxBatchBytes() == 524_288
        config.gzipThresholdBytes() == 32_768
        config.flushIntervalMillis() == 50
        config.sendTimeoutMillis() == 200
    }

    def "每个 JVM 参数均优先于同名环境变量，空白参数回退环境变量"() {
        when:
        def config = read([
                'neocat.endpoint': ' https://property.example/api/v1/ingest ',
                'neocat.service.name': 'property-service', 'neocat.instance.id': 'property-node',
                'neocat.token': 'property-token', 'neocat.queue.capacity': '12', 'neocat.max.nodes.per.tree': '21',
                'neocat.batch.size': '3', 'neocat.flush.interval.millis': '25',
                'neocat.send.timeout.millis': '100'], [
                NEOCAT_ENDPOINT: 'http://env.example/api/v1/ingest',
                NEOCAT_SERVICE_NAME: 'env-service', NEOCAT_INSTANCE_ID: 'env-node', NEOCAT_TOKEN: 'env-token',
                NEOCAT_QUEUE_CAPACITY: '99', NEOCAT_BATCH_SIZE: '9', NEOCAT_MAX_NODES_PER_TREE: '34',
                NEOCAT_FLUSH_INTERVAL_MILLIS: '999', NEOCAT_SEND_TIMEOUT_MILLIS: '888'])

        then:
        config.endpoint() == 'https://property.example/api/v1/ingest'
        config.serviceName() == 'property-service'
        config.instanceId() == 'property-node'
        config.token() == 'property-token'
        config.queueCapacity() == 12
        config.maxNodesPerTree() == 21
        config.batchSize() == 3
        config.flushIntervalMillis() == 25
        config.sendTimeoutMillis() == 100
        read(['neocat.service.name': '  '], [NEOCAT_SERVICE_NAME: 'environment']).serviceName() == 'environment'
    }

    def "缺省配置不伪造服务名，数值取稳定默认值"() {
        when:
        def config = read([:], [:])

        then:
        config.endpoint() == ''
        config.serviceName() == ''
        config.token() == ''
        config.queueCapacity() == 10_000
        config.maxNodesPerTree() == 2000
        config.batchSize() == 100
        config.maxBatchBytes() == ClientConfig.DEFAULT_MAX_BATCH_BYTES
        config.gzipThresholdBytes() == ClientConfig.DEFAULT_GZIP_THRESHOLD_BYTES
        config.flushIntervalMillis() == 1000
        config.sendTimeoutMillis() == 3000
    }

    def "非法、非正数和溢出数值回退默认值 #value"() {
        when:
        def config = read([:], [NEOCAT_QUEUE_CAPACITY: value, NEOCAT_BATCH_SIZE: value, NEOCAT_MAX_NODES_PER_TREE: value,
                               NEOCAT_MAX_BATCH_BYTES: value, NEOCAT_GZIP_THRESHOLD_BYTES: value,
                               NEOCAT_FLUSH_INTERVAL_MILLIS: value, NEOCAT_SEND_TIMEOUT_MILLIS: value])

        then:
        config.queueCapacity() == 10_000
        config.batchSize() == 100
        config.maxBatchBytes() == ClientConfig.DEFAULT_MAX_BATCH_BYTES
        config.gzipThresholdBytes() == ClientConfig.DEFAULT_GZIP_THRESHOLD_BYTES
        config.flushIntervalMillis() == 1000
        config.sendTimeoutMillis() == 3000
        config.maxNodesPerTree() == 2000

        where:
        value << ['not-a-number', '0', '-1', '9223372036854775808']
    }

    def "超出 int 范围的队列和批次数值回退默认值"() {
        expect:
        read([:], [NEOCAT_QUEUE_CAPACITY: '2147483648', NEOCAT_BATCH_SIZE: '2147483648']).queueCapacity() == 10_000
        read([:], [NEOCAT_QUEUE_CAPACITY: '2147483648', NEOCAT_BATCH_SIZE: '2147483648']).batchSize() == 100
    }

    def "非法上报地址不可创建客户端 #endpoint"() {
        when:
        read([:], [NEOCAT_ENDPOINT: endpoint])

        then:
        thrown(IllegalArgumentException)

        where:
        endpoint << ['not a URL', 'ftp://example.com/data', 'http:///missing-host', 'http://user:secret@example.com/ingest']
    }
}
