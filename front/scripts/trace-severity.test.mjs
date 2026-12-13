import { test } from "node:test";
import assert from "node:assert/strict";
import {
  classifyNodeSeverity,
  messageTreeRows,
  summarizeMessageTree,
  summarizeTrace,
} from "../src/domain/message-tree.ts";

test("节点严重度区分正常、仅慢、仅异常与「耗时长 && 异常」着重标红", () => {
  const thresholds = { url: 1000, sql: 100, call: 500, cache: 50 };
  const normal = { nodeId: "n1", kind: "TRANSACTION", category: "SQL", name: "select_order", status: "0", durationMs: 18, detail: "", availability: "PRESENT" };
  const slowOnly = { nodeId: "n2", kind: "TRANSACTION", category: "SQL", name: "update_lock", status: "0", durationMs: 120, detail: "", availability: "PRESENT" };
  const errorOnly = { nodeId: "n3", kind: "TRANSACTION", category: "SQL", name: "insert_item", status: "ERR", durationMs: 15, detail: "dup", availability: "PRESENT" };
  const critical = { nodeId: "n4", kind: "TRANSACTION", category: "CALL", name: "pay.charge", status: "ERR", durationMs: 590, detail: "timeout", availability: "PRESENT" };

  assert.equal(classifyNodeSeverity(normal, 1, 642, thresholds), "normal");
  assert.equal(classifyNodeSeverity(slowOnly, 1, 642, thresholds), "slow");
  assert.equal(classifyNodeSeverity(errorOnly, 1, 642, thresholds), "error");
  assert.equal(classifyNodeSeverity(critical, 1, 642, thresholds), "critical");
});

test("MessageTree 展开保留父子连接元数据与顺序相对偏移", () => {
  const rows = messageTreeRows([
    { nodeId: "root", kind: "TRANSACTION", category: "URL", name: "POST /orders", status: "0", durationMs: 642, detail: "" },
    { nodeId: "sql", parentNodeId: "root", kind: "TRANSACTION", category: "SQL", name: "select", status: "0", durationMs: 20, detail: "" },
    { nodeId: "evt", parentNodeId: "sql", kind: "EVENT", category: "business", name: "loaded", status: "0", durationMs: 0, detail: "" },
    { nodeId: "call", parentNodeId: "root", kind: "TRANSACTION", category: "CALL", name: "pay", status: "ERR", durationMs: 590, detail: "", downstreamService: "pay" },
  ]);

  assert.equal(rows[0].hasChildren, true);
  assert.equal(rows[1].isLastSibling, false);
  assert.equal(rows[1].hasChildren, true);
  assert.deepEqual(rows[2].ancestorHasNext, [true]);
  assert.equal(rows[2].isLastSibling, true);
  assert.equal(rows[3].isLastSibling, true);
  assert.equal(rows[3].relOffsetMs, 20);
});

test("summarizeMessageTree 仅统计单棵本地树指标", () => {
  const summary = summarizeMessageTree(
    [
      { nodeId: "n1", kind: "TRANSACTION", category: "URL", name: "POST /orders", status: "0", durationMs: 642, detail: "" },
      { nodeId: "n2", parentNodeId: "n1", kind: "TRANSACTION", category: "CALL", name: "pay.charge", status: "ERR", durationMs: 590, detail: "timeout" },
    ],
    "order",
  );

  assert.equal(summary.totalDurationMs, 642);
  assert.equal(summary.nodeCount, 2);
  assert.equal(summary.anomalyCount, 1);
  assert.equal(summary.bottleneck?.name, "pay.charge");
  assert.equal(summary.bottleneck?.critical, true);
});

test("summarizeTrace 准确提取合并后跨服务总耗时、服务/树数、节点总数与瓶颈", () => {
  const summary = summarizeTrace([
    {
      nodeId: "n1",
      parentNodeId: null,
      messageId: "t1-n1",
      service: "order",
      instance: "10.0.0.8",
      kind: "TRANSACTION",
      category: "URL",
      name: "POST /orders",
      status: "0",
      timestamp: 1000,
      durationMs: 642,
      detail: "",
      availability: "PRESENT",
      treeRoot: true,
      children: [
        {
          nodeId: "n2",
          parentNodeId: "n1",
          messageId: "t1-n1",
          service: "order",
          instance: "10.0.0.8",
          kind: "TRANSACTION",
          category: "CALL",
          name: "pay.charge",
          status: "ERR",
          timestamp: 1010,
          durationMs: 590,
          detail: "timeout",
          downstreamService: "stock",
          availability: "PRESENT",
          treeRoot: false,
          children: [
            {
              nodeId: "missing:stock:n2",
              parentNodeId: null,
              messageId: "missing:stock:n2",
              service: "stock",
              instance: "",
              kind: "TRANSACTION",
              category: "CALL",
              name: "stock",
              status: "ERROR",
              timestamp: 1010,
              durationMs: 0,
              detail: "",
              availability: "MISSING",
              reason: "未收到下游 MessageTree",
              treeRoot: true,
              children: [],
            },
          ],
        },
      ],
    },
  ]);

  assert.equal(summary.totalDurationMs, 642);
  assert.equal(summary.serviceCount, 2);
  assert.equal(summary.messageTreeCount, 2);
  assert.equal(summary.maxDepth, 3);
  assert.equal(summary.nodeCount, 3);
  assert.equal(summary.missingTrees, 1);
  assert.equal(summary.anomalyCount, 2);
  assert.deepEqual(summary.servicePath, ["order", "stock"]);
  assert.equal(summary.bottleneck?.name, "pay.charge");
  assert.equal(summary.bottleneck?.critical, true);
});
