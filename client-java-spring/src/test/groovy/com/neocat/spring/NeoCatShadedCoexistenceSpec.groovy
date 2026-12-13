package com.neocat.spring

import com.neocat.client.NeoCat
import spock.lang.Specification
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.jar.JarFile

/**
 * T4.2 发布前守门冒烟测试：
 * <ol>
 *   <li>验证 {@code client-java} shaded JAR 零未重定位的 Protobuf/Protocol/Guava/Spring 残留；</li>
 *   <li>在隔离 {@link URLClassLoader} 中同时挂载不兼容版本的 {@code com.google.protobuf.*}、
 *       {@code com.google.common.*} 与 {@code com.neocat.protocol.ingest.v1.*} 冲突桩类，
 *       端到端跑通 Transaction / RemoteCall / Event / Error / Metric / JvmHeartbeat 序列化，
 *       既证明共存零冲突，也证明 {@code minimizeJar} 未误删运行期反射所需类。</li>
 * </ol>
 */
class NeoCatShadedCoexistenceSpec extends Specification {

    @TempDir
    Path tempDir

    def "client-java-spring 类路径无 Guava 且 client-java 降级 POM 零三方运行时依赖"() {
        given:
        File reducedPom = new File('../client-java/target/dependency-reduced-pom.xml')

        expect: "Guava 在反应堆与独立构建中均彻底消失"
        this.class.classLoader.getResource('com/google/common') == null

        and: "发往仓库的 dependency-reduced-pom.xml 不再传递声明 protobuf-java 或 guava"
        reducedPom.isFile()
        def pomXml = reducedPom.text
        !pomXml.contains('<artifactId>protobuf-java</artifactId>')
        !pomXml.contains('<artifactId>guava</artifactId>')
    }

    def "shaded client-java JAR 结构干净且无三方包泄漏"() {
        given:
        File shadedJar = locateShadedClientJar()

        when:
        List<String> entries = []
        new JarFile(shadedJar).withCloseable { jar ->
            jar.entries().asIterator().each { entries << it.name }
        }

        then:
        shadedJar.isFile()
        entries.any { it == 'com/neocat/client/NeoCat.class' }
        entries.any { it.startsWith('com/neocat/client/shaded/protobuf/') }
        entries.any { it.startsWith('com/neocat/client/shaded/protocol/ingest/v1/') }
        entries.every { !it.startsWith('com/google/protobuf/') }
        entries.every { !it.startsWith('com/neocat/protocol/') }
        entries.every { !it.startsWith('com/google/common/') }
        entries.every { !it.startsWith('org/springframework/') }
    }

    def "与外部不兼容版本 Protobuf/Guava/Protocol 共存于同一类加载器仍可端到端完整上报"() {
        given: "编译一组不兼容的外部 Protobuf / Guava / Protocol 冲突桩类"
        Path conflictClassesDir = compileIncompatibleStubs(tempDir)
        File shadedJar = locateShadedClientJar()
        URL[] urls = [conflictClassesDir.toUri().toURL(), shadedJar.toURI().toURL()] as URL[]

        when: "在以 platform classloader 为父的隔离类加载器内运行 shaded SDK"
        List<byte[]> capturedPayloads = new CopyOnWriteArrayList<>()
        new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()).withCloseable { isolated ->
            // 确认冲突桩类确实在同一类加载器上优先加载且可用
            assert isolated.loadClass('com.google.protobuf.CodedOutputStream').classLoader == isolated
            assert isolated.loadClass('com.google.common.collect.Lists').classLoader == isolated
            assert isolated.loadClass('com.neocat.protocol.ingest.v1.IngestRequest').classLoader == isolated

            Class<?> neoCatClass = isolated.loadClass('com.neocat.client.NeoCat')
            Class<?> configClass = isolated.loadClass('com.neocat.client.ClientConfig')
            Class<?> senderInterface = isolated.loadClass('com.neocat.client.MessageSender')

            Object builder = configClass.getMethod('builder').invoke(null)
            builder.class.getMethod('queueCapacity', int).invoke(builder, 100)
            builder.class.getMethod('batchSize', int).invoke(builder, 10)
            builder.class.getMethod('flushIntervalMillis', long).invoke(builder, 20L)
            Object config = builder.class.getMethod('build').invoke(builder)

            Object proxySender = Proxy.newProxyInstance(
                    isolated,
                    [senderInterface] as Class<?>[],
                    { Object proxy, method, Object[] args ->
                        if (method.name == 'send' && args?.length == 1) {
                            capturedPayloads.add((byte[]) args[0])
                        }
                        return null
                    } as InvocationHandler)

            neoCatClass.getMethod('init', configClass, String, String, senderInterface)
                    .invoke(null, config, 'coexist-svc', '10.0.0.9', proxySender)
            try {
                Object tx = neoCatClass.getMethod('newTransaction', String, String)
                        .invoke(null, 'URL', 'GET /coexist')
                tx.class.getMethod('addTag', String, String).invoke(tx, 'env', 'smoke')

                Object remote = neoCatClass.getMethod('newRemoteCall', String, String, String)
                        .invoke(null, 'pay-svc', 'HTTP', 'POST /pay')
                remote.class.getMethod('setDownstreamAddress', String).invoke(remote, '10.0.0.2:8080')
                remote.class.getMethod('complete').invoke(remote)

                neoCatClass.getMethod('logEvent', String, String, String)
                        .invoke(null, 'business', 'checked', '0')
                neoCatClass.getMethod('logError', String, String, Throwable)
                        .invoke(null, 'Error', 'boom', new IllegalStateException('coexist-err'))
                neoCatClass.getMethod('logMetric', String, double, Map)
                        .invoke(null, 'order.cnt', 3.0d, [region: 'hz'])
                tx.class.getMethod('complete').invoke(tx)

                neoCatClass.getMethod('logJvmHeartbeat').invoke(null)
                assert neoCatClass.getMethod('awaitFlush', long).invoke(null, 3000L)
            } finally {
                neoCatClass.getMethod('shutdown', long).invoke(null, 500L)
            }
        }

        then: "产出的线协议字节流合法且包含全部节点类型，无任何 LinkageError"
        !capturedPayloads.isEmpty()
        def trees = TestIngestDecoder.parseTrees(capturedPayloads)
        trees.size() == 2
        def mainTree = trees[0]
        mainTree.serviceName == 'coexist-svc'
        mainTree.nodesCount == 5
        mainTree.nodesList*.kind*.name() == ['TRANSACTION', 'TRANSACTION', 'EVENT', 'EVENT', 'METRIC']
        mainTree.getNodes(3).hasException()
        mainTree.getNodes(3).exception.exceptionName == 'java.lang.IllegalStateException'

        def hbTree = trees[1]
        hbTree.nodesCount == 1
        hbTree.getNodes(0).kind.name() == 'HEARTBEAT'
        hbTree.getNodes(0).heartbeat.presenceAware
    }

    private static File locateShadedClientJar() {
        File location = new File(NeoCat.protectionDomain.codeSource.location.toURI())
        if (location.isFile() && location.name.endsWith('.jar')) {
            return location
        }
        File targetDir = new File('../client-java/target')
        File candidate = targetDir.listFiles()?.find {
            it.isFile() && it.name.startsWith('neocat-client-java-') && it.name.endsWith('.jar')
                    && !it.name.endsWith('-sources.jar') && !it.name.startsWith('original-')
        }
        if (candidate != null) {
            return candidate
        }
        throw new IllegalStateException('未找到已打包的 neocat-client-java shaded JAR：' + location)
    }

    private static Path compileIncompatibleStubs(Path root) {
        Path srcDir = root.resolve('stubs-src')
        Path outDir = root.resolve('stubs-classes')
        Files.createDirectories(outDir)
        Map<String, String> stubs = [
                'com/google/protobuf/CodedOutputStream.java' :
                        'package com.google.protobuf; public final class CodedOutputStream { public static String legacyMarker() { return "old-protobuf"; } }',
                'com/google/protobuf/GeneratedMessageV3.java':
                        'package com.google.protobuf; public abstract class GeneratedMessageV3 { public static String legacyMarker() { return "old-protobuf"; } }',
                'com/google/common/collect/Lists.java'       :
                        'package com.google.common.collect; public final class Lists { public static String legacyMarker() { return "old-guava"; } }',
                'com/neocat/protocol/ingest/v1/IngestRequest.java':
                        'package com.neocat.protocol.ingest.v1; public final class IngestRequest { public static String backendMarker() { return "backend-proto"; } }'
        ]
        List<String> filePaths = []
        stubs.each { relPath, content ->
            Path file = srcDir.resolve(relPath)
            Files.createDirectories(file.parent)
            Files.writeString(file, content, StandardCharsets.UTF_8)
            filePaths << file.toAbsolutePath().toString()
        }
        def compiler = ToolProvider.getSystemJavaCompiler()
        assert compiler != null : '共存测试需要 JDK 编译器'
        List<String> args = ['-proc:none', '-d', outDir.toAbsolutePath().toString()] + filePaths
        int exitCode = compiler.run(null, null, null, args as String[])
        assert exitCode == 0 : '编译冲突桩类失败'
        return outDir
    }
}
