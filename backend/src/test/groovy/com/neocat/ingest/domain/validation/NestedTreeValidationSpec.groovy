package com.neocat.ingest.domain.validation

import com.neocat.ingest.domain.tree.MessageTree
import com.neocat.ingest.domain.tree.NodeKind
import com.neocat.ingest.domain.tree.RawNode
import spock.lang.Specification
import spock.lang.Unroll

class NestedTreeValidationSpec extends Specification {
    def validator = new TreeValidator()

    static RawNode node(String id, String parent = null, NodeKind kind = NodeKind.TRANSACTION) {
        new RawNode(id, kind, 'URL', id, '0', 1, 10, parent, null, null, null, null, [:])
    }

    static MessageTree tree(List<RawNode> nodes) {
        new MessageTree('s', 'i', 'm', 'm', null, '', 1, nodes)
    }

    def '接受多层父子节点，父节点无需出现在子节点之前，兼容历史平铺树'() {
        expect:
        validator.validateTree(tree([node('e', 'b', NodeKind.EVENT), node('b', 'a'), node('a')])).valid
        validator.validateTree(tree([node('a'), node('b')])).valid
    }

    @Unroll
    def '整树拒绝非法本地父子关系：#label'() {
        expect:
        !validator.validateTree(tree(nodes)).valid
        validator.validateTree(tree(nodes)).code == ValidationOutcome.MALFORMED_TREE

        where:
        label      | nodes
        '悬空父节点' | [node('a', 'missing')]
        '自引用'     | [node('a', 'a')]
        '闭环'       | [node('a', 'b'), node('b', 'a')]
        '独立环'     | [node('root'), node('a', 'b'), node('b', 'a')]
        'Event 非范围节点不能有孩子' | [node('event', null, NodeKind.EVENT), node('child', 'event')]
    }

    def '2000 层树校验不依赖递归栈'() {
        expect:
        validator.validateTree(tree((0..<2000).collect { node("n$it", it ? "n${it - 1}" : null) })).valid
    }
}
