import { test } from "node:test";
import assert from "node:assert/strict";
import { traceSpanRows } from "../src/domain/trace-spans.ts";
import { setupComponent, compileComponentTemplate } from "./sfc-setup.mjs";

const span = (nodeId, parentNodeId) => ({ nodeId, parentNodeId, name: nodeId });

test("本地 Transaction/Event 按父子顺序展开，支持子节点先到及兄弟节点", () => {
  const rows = traceSpanRows([span("event", "sql"), span("root"), span("sql", "root"), span("cache", "root")]);
  assert.deepEqual(rows.map(({ span, depth }) => [span.nodeId, depth]),
    [["root", 0], ["sql", 1], ["event", 2], ["cache", 1]]);
});

test("旧平铺数据、孤儿、自环与环不导致漏行或死循环", () => {
  const rows = traceSpanRows([span("old"), span("orphan", "missing"), span("self", "self"), span("a", "b"), span("b", "a")]);
  assert.equal(rows.length, 5);
  assert.equal(new Set(rows.map(({ span }) => span.nodeId)).size, 5);
});

test("深层调用树采用迭代展开", () => {
  const rows = traceSpanRows(Array.from({ length: 10000 }, (_, i) => span(String(i), i ? String(i - 1) : undefined)));
  assert.equal(rows.at(-1).depth, 9999);
});

test("真实 Trace 组件绑定本地深度和父子顺序，同时保留跨服务子树", () => {
  const state = setupComponent("../src/components/TraceTreeNode.vue", {
    node: { spans: [span("event", "sql"), span("root"), span("sql", "root")], children: [], availability: "PRESENT" },
    depth: 0,
  }, { "../domain/trace-spans": { traceSpanRows } });
  assert.deepEqual(Array.from(state.spanRows.value, ({ span, depth }) => [span.nodeId, depth]),
    [["root", 0], ["sql", 1], ["event", 2]]);
  const { source, compiled } = compileComponentTemplate("../src/components/TraceTreeNode.vue");
  assert.deepEqual(compiled.errors, []);
  assert.match(source, /:data-depth="spanDepth"/);
  assert.match(source, /:style="\{ paddingLeft:/);
  assert.match(source, /<TraceTreeNode/);
});
