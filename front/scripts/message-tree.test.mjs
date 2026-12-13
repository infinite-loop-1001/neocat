import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  classifyNodeSeverity,
  DEFAULT_SLOW_THRESHOLDS,
  defaultCollapsedKeys,
  messageTreeRows,
  traceTreeRows,
} from "../src/domain/message-tree.ts";
import { setupComponent, compileComponentTemplate } from "./sfc-setup.mjs";

const node = (nodeId, parentNodeId) => ({
  nodeId,
  parentNodeId,
  kind: "TRANSACTION",
  category: "URL",
  name: nodeId,
  status: "0",
  durationMs: 10,
  detail: "",
});

test("单棵 MessageTree 按父子顺序展开，支持子节点先到及兄弟节点", () => {
  const rows = messageTreeRows([
    node("event", "sql"),
    node("root"),
    node("sql", "root"),
    node("cache", "root"),
  ]);
  assert.deepEqual(
    rows.map(({ node: n, depth }) => [n.nodeId, depth]),
    [["root", 0], ["sql", 1], ["event", 2], ["cache", 1]],
  );
});

test("旧平铺数据、孤儿、自环与环不导致漏行或死循环", () => {
  const rows = messageTreeRows([
    node("old"),
    node("orphan", "missing"),
    node("self", "self"),
    node("a", "b"),
    node("b", "a"),
  ]);
  assert.equal(rows.length, 5);
  assert.equal(new Set(rows.map(({ node: n }) => n.nodeId)).size, 5);
});

test("深层调用树采用迭代展开", () => {
  const rows = messageTreeRows(
    Array.from({ length: 10000 }, (_, i) => node(String(i), i ? String(i - 1) : undefined)),
  );
  assert.equal(rows.at(-1).depth, 9999);
});

test("跨服务组合 Trace 把下游 MessageTree 直接嵌在对应 CALL 事务节点下，并支持折叠", () => {
  const roots = [
    {
      nodeId: "a1",
      parentNodeId: null,
      messageId: "t1-a1",
      service: "order",
      instance: "10.0.0.1",
      kind: "TRANSACTION",
      category: "URL",
      name: "POST /orders",
      status: "0",
      timestamp: 1000,
      durationMs: 120,
      detail: "",
      availability: "PRESENT",
      treeRoot: true,
      children: [
        {
          nodeId: "a2",
          parentNodeId: "a1",
          messageId: "t1-a1",
          service: "order",
          instance: "10.0.0.1",
          kind: "TRANSACTION",
          category: "CALL",
          name: "POST /pay",
          status: "0",
          timestamp: 1020,
          durationMs: 50,
          detail: "",
          downstreamService: "pay",
          availability: "PRESENT",
          treeRoot: false,
          children: [
            {
              nodeId: "b1",
              parentNodeId: null,
              messageId: "t1-b1",
              service: "pay",
              instance: "10.0.0.2",
              kind: "TRANSACTION",
              category: "URL",
              name: "POST /pay",
              status: "0",
              timestamp: 1025,
              durationMs: 40,
              detail: "",
              availability: "PRESENT",
              treeRoot: true,
              children: [
                {
                  nodeId: "b2",
                  parentNodeId: "b1",
                  messageId: "t1-b1",
                  service: "pay",
                  instance: "10.0.0.2",
                  kind: "TRANSACTION",
                  category: "SQL",
                  name: "update_payment",
                  status: "0",
                  timestamp: 1030,
                  durationMs: 20,
                  detail: "",
                  availability: "PRESENT",
                  treeRoot: false,
                  children: [],
                },
              ],
            },
          ],
        },
      ],
    },
  ];

  const expanded = traceTreeRows(roots);
  assert.deepEqual(
    expanded.map((r) => [r.node.service, r.node.nodeId, r.depth, r.isServiceHop]),
    [
      ["order", "a1", 0, false],
      ["order", "a2", 1, false],
      ["pay", "b1", 2, true],
      ["pay", "b2", 3, false],
    ],
  );

  const collapsed = traceTreeRows(roots, new Set(["t1-b1:b1"]));
  assert.deepEqual(
    collapsed.map((r) => r.node.nodeId),
    ["a1", "a2", "b1"],
  );
  assert.equal(collapsed[2].collapsed, true);

  const autoCollapsed = defaultCollapsedKeys(roots, 2);
  assert.equal(autoCollapsed.has("t1-b1:b1"), true);
});

test("MessageNodeTable 与双入口视图模板编译通过且不含 span 术语", () => {
  const rows = messageTreeRows([node("event", "sql"), node("root"), node("sql", "root")], {
    service: "order",
    messageId: "t1-root",
  });
  const state = setupComponent("../src/components/MessageNodeTable.vue", {
    rows,
    rootDurationMs: 10,
    crossService: false,
  }, {
    "../domain/message-tree": { classifyNodeSeverity, DEFAULT_SLOW_THRESHOLDS },
  });
  assert.deepEqual(
    Array.from(state.decoratedRows.value, ({ node: n, depth }) => [n.nodeId, depth]),
    [["root", 0], ["sql", 1], ["event", 2]],
  );

  for (const path of [
    "../src/components/MessageNodeTable.vue",
    "../src/views/MessageTreeView.vue",
    "../src/views/TraceView.vue",
  ]) {
    const { compiled } = compileComponentTemplate(path);
    assert.deepEqual(compiled.errors, [], `${path} 模板编译应无错误`);
    const raw = readFileSync(new URL(path, import.meta.url), "utf8");
    assert.doesNotMatch(raw, /SPAN\s*总数|TraceSpan|trace-span/i, `${path} 不应泄漏 span 术语`);
  }
});
