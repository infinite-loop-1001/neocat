package com.neocat.client

import spock.lang.Specification
import com.google.protobuf.MessageLite.Builder

class LocalMessageTreeSpec extends Specification {

    def '采集模型不持有协议消息或 Builder，SDK 方法不通过参数或返回值传递 Builder'() {
        expect:
        [ClientMessage, Transaction, AtomicMessage].every { type ->
            type.declaredFields.every { field ->
                !Builder.isAssignableFrom(field.type) &&
                        (!field.type.packageName.startsWith('com.neocat.protocol.') || field.type.isEnum())
            }
        }
        [ClientMessage, Transaction, AtomicMessage, LocalMessageTree, TraceContext, NeoCatClient].every { type ->
            type.declaredMethods.every { method ->
                !Builder.isAssignableFrom(method.returnType) &&
                        method.parameterTypes.every { !Builder.isAssignableFrom(it) }
            }
        }
    }

    def '树只持有根消息，投递时前序平铺普通消息并生成父引用'() {
        given:
        def tree = new LocalMessageTree('service', 'instance', '4bf92f3577b34da6a3ce929d0e0e4736', 'message', 'message', '')
        def root = new Transaction(null, 'URL', 'root')
        def child = new Transaction(null, 'SQL', 'child')
        def event = AtomicMessage.event('business', 'event', '0')
        root.children.add(child)
        child.children.add(event)
        tree.setMessage(root)
        child.setStatus(new IllegalStateException('failed'))
        child.complete()
        root.complete()

        when:
        def snapshot = tree.toProtocol()
        tree.reset()

        then:
        snapshot.nodesList*.name == ['root', 'child', 'event']
        snapshot.getNodes(0).status == '0'
        snapshot.getNodes(1).status == 'ERROR'
        snapshot.getNodes(1).exception.exceptionMessage == 'failed'
        snapshot.getNodes(1).parentNodeId == snapshot.getNodes(0).nodeId
        snapshot.getNodes(2).parentNodeId == snapshot.getNodes(1).nodeId
        snapshot.treeTimestamp == snapshot.nodesList*.timestamp.min()
        snapshot.rootMessageId == 'message'
        tree.message == null
        root.children.empty
        child.children.empty
        snapshot.nodesCount == 3
    }

    def '原子消息直接作为根，采集时复制标签且不提前构造协议节点'() {
        given:
        def labels = [region: 'original']
        def message = AtomicMessage.metric('requests', 3, labels)
        def tree = new LocalMessageTree('service', 'instance', '4bf92f3577b34da6a3ce929d0e0e4736', 'message', 'upstream', '00f067aa0ba902b7')
        tree.setMessage(message)
        labels.region = 'changed'

        when:
        def snapshot = tree.toProtocol()

        then:
        snapshot.traceId == '4bf92f3577b34da6a3ce929d0e0e4736'
        snapshot.rootMessageId == 'upstream'
        snapshot.callerNodeId == '00f067aa0ba902b7'
        snapshot.nodesCount == 1
        snapshot.getNodes(0).parentNodeId == ''
        snapshot.getNodes(0).metric.value == 3
        snapshot.getNodes(0).metric.labelsMap == [region: 'original']
    }
}
