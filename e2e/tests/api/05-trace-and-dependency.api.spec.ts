import { expect, test } from "@playwright/test";
import { ingestTrees } from "../../helpers/ingest-client.js";
import { stepCheck } from "../../helpers/step-evidence.js";
import { waitUntil } from "../../helpers/poll.js";
import {
  buildTree,
  messageIdOf,
  randomNodeId,
  randomTraceId,
  txNode,
  uniqueService,
  type BuiltTree,
} from "../../helpers/proto.js";
import { ensureSafeCurrentHourWindow, safeCurrentHourTimestamps } from "../../helpers/time.js";

interface DependencyRow {
  peer: string;
  calls: number;
  failureRate: number | null;
  avg: number | null;
  tp99: number | null;
}

interface MessageTreeResponse {
  messageId: string;
  traceId: string;
  parentMessageId: string | null;
  callerNodeId: string | null;
  service: string;
  instance: string;
  treeTimestamp: number;
  expired: boolean;
  nodes: Array<{
    nodeId: string;
    parentNodeId: string | null;
    kind: string;
    category: string;
    name: string;
  }>;
}

interface TraceNodeDto {
  nodeId: string;
  parentNodeId: string | null;
  messageId: string;
  service: string;
  instance: string | null;
  kind: string;
  category: string | null;
  name: string;
  status: string;
  durationMs: number;
  downstreamService: string | null;
  availability: "PRESENT" | "MISSING" | "EXPIRED";
  treeRoot: boolean;
  children: TraceNodeDto[];
}

interface TraceResponse {
  traceId: string;
  focusMessageId: string | null;
  expired: boolean;
  missingTrees: number;
  expiredTrees: number;
  truncated: boolean;
  roots: TraceNodeDto[];
}

function findTraceNode(
  roots: TraceNodeDto[],
  predicate: (node: TraceNodeDto) => boolean,
): TraceNodeDto | undefined {
  for (const node of roots) {
    if (predicate(node)) {
      return node;
    }
    const found = findTraceNode(node.children ?? [], predicate);
    if (found) {
      return found;
    }
  }
  return undefined;
}

test.describe("05 Trace Assembly & Dependency Graph", () => {
  test("上下游依赖精确统计（calls=10, failureRate=0.2，下游缺失 3 棵树不丢依赖边）", async ({
    request,
  }) => {
    await ensureSafeCurrentHourWindow();
    const svcUp = uniqueService("dep-up");
    const svcDown = uniqueService("dep-down");
    const ts = safeCurrentHourTimestamps(10, 20);

    const trees: BuiltTree[] = [];
    for (let i = 0; i < 10; i++) {
      const traceId = randomTraceId();
      const upRootId = randomNodeId();
      const callNodeId = randomNodeId();
      const upMsgId = messageIdOf(traceId, upRootId);
      const failed = i < 2;

      trees.push(
        buildTree({
          serviceName: svcUp,
          instanceId: "up-1",
          traceId,
          messageId: upMsgId,
          nodes: [
            txNode({ nodeId: upRootId, category: "URL", name: "/e2e/checkout", timestamp: ts[i], durationMs: 80 }),
            txNode({
              nodeId: callNodeId,
              parentNodeId: upRootId,
              category: "CALL",
              name: `HTTP ${svcDown}/charge`,
              timestamp: ts[i] + 5,
              durationMs: 40,
              status: failed ? "ERROR" : "0",
              remoteCall: {
                downstreamService: svcDown,
                downstreamAddress: "10.0.0.2:8080",
                callType: "HTTP",
                status: failed ? "ERROR" : "0",
              },
            }),
          ],
        }),
      );

      // 故意只上报 7 棵下游树，3 棵缺失，验证上游依赖边不丢失
      if (i < 7) {
        const downRootId = randomNodeId();
        trees.push(
          buildTree({
            serviceName: svcDown,
            instanceId: "down-1",
            traceId,
            messageId: messageIdOf(traceId, downRootId),
            parentMessageId: upMsgId,
            callerNodeId: callNodeId,
            nodes: [
              txNode({
                nodeId: downRootId,
                category: "URL",
                name: "/charge",
                timestamp: ts[i] + 8,
                durationMs: 30,
                status: failed ? "ERROR" : "0",
              }),
            ],
          }),
        );
      }
    }

    await stepCheck("17 棵树都被接受", async () => {
      const res = await ingestTrees(request, trees);
      expect(res.httpStatus).toBe(202);
      expect(res.body.acceptedTrees).toBe(17);
    });

    await stepCheck("下游依赖 calls=10、failureRate=0.2，缺 3 棵树也不丢边", async () => {
    const downstreamRows = await waitUntil(
      async () => {
        const r = await request.get(
          `/api/reports/dependency/downstream?service=${encodeURIComponent(svcUp)}&range=RECENT_1H`,
        );
        expect(r.status()).toBe(200);
        return (await r.json()) as DependencyRow[];
      },
      (rows) => rows.some((r) => r.peer === svcDown && r.calls === 10),
      { description: `downstream dependency ${svcUp} -> ${svcDown} calls=10` },
    );

    const downEdge = downstreamRows.find((r) => r.peer === svcDown)!;
    expect(downEdge.calls).toBe(10);
    expect(Number(downEdge.failureRate)).toBeCloseTo(0.2, 5);
    expect(Number(downEdge.avg)).toBeCloseTo(40, 3);
    expect(downEdge.tp99).not.toBeNull();
    });

    await stepCheck("上游依赖同样是 calls=10、failureRate=0.2", async () => {
    const upstreamRows = await waitUntil(
      async () => {
        const r = await request.get(
          `/api/reports/dependency/upstream?service=${encodeURIComponent(svcDown)}&range=RECENT_1H`,
        );
        expect(r.status()).toBe(200);
        return (await r.json()) as DependencyRow[];
      },
      (rows) => rows.some((r) => r.peer === svcUp && r.calls === 10),
      { description: `upstream dependency ${svcDown} <- ${svcUp} calls=10` },
    );

    const upEdge = upstreamRows.find((r) => r.peer === svcUp)!;
    expect(upEdge.calls).toBe(10);
    expect(Number(upEdge.failureRate)).toBeCloseTo(0.2, 5);
    });
  });

  test("单服务 MessageTree 隔离、parentMessageId 回显与三跳 A -> B -> C Trace 组装及 messageId 反查", async ({
    request,
  }) => {
    await ensureSafeCurrentHourWindow();
    const svcA = uniqueService("trace-a");
    const svcB = uniqueService("trace-b");
    const svcC = uniqueService("trace-c");
    const [baseTs] = safeCurrentHourTimestamps(1);

    const traceId = randomTraceId();
    const aRootId = randomNodeId();
    const aCallId = randomNodeId();
    const bRootId = randomNodeId();
    const bCallId = randomNodeId();
    const cRootId = randomNodeId();
    const cSqlId = randomNodeId();

    const msgA = messageIdOf(traceId, aRootId);
    const msgB = messageIdOf(traceId, bRootId);
    const msgC = messageIdOf(traceId, cRootId);

    const treeA = buildTree({
      serviceName: svcA,
      instanceId: "a-1",
      traceId,
      messageId: msgA,
      nodes: [
        txNode({ nodeId: aRootId, category: "URL", name: "/api/a", timestamp: baseTs, durationMs: 120 }),
        txNode({
          nodeId: aCallId,
          parentNodeId: aRootId,
          category: "CALL",
          name: "HTTP /api/b",
          timestamp: baseTs + 10,
          durationMs: 90,
          remoteCall: { downstreamService: svcB, callType: "HTTP", status: "0" },
        }),
      ],
    });

    const treeB = buildTree({
      serviceName: svcB,
      instanceId: "b-1",
      traceId,
      messageId: msgB,
      parentMessageId: msgA,
      callerNodeId: aCallId,
      nodes: [
        txNode({ nodeId: bRootId, category: "URL", name: "/api/b", timestamp: baseTs + 15, durationMs: 70 }),
        txNode({
          nodeId: bCallId,
          parentNodeId: bRootId,
          category: "CALL",
          name: "RPC /api/c",
          timestamp: baseTs + 20,
          durationMs: 40,
          remoteCall: { downstreamService: svcC, callType: "RPC", status: "0" },
        }),
      ],
    });

    const treeC = buildTree({
      serviceName: svcC,
      instanceId: "c-1",
      traceId,
      messageId: msgC,
      parentMessageId: msgB,
      callerNodeId: bCallId,
      nodes: [
        txNode({ nodeId: cRootId, category: "URL", name: "/api/c", timestamp: baseTs + 25, durationMs: 30 }),
        txNode({ nodeId: cSqlId, parentNodeId: cRootId, category: "SQL", name: "SELECT * FROM items", timestamp: baseTs + 28, durationMs: 12 }),
      ],
    });

    await stepCheck("A、B、C 三棵树都被接受", async () => {
      const ingestRes = await ingestTrees(request, [treeA, treeB, treeC]);
      expect(ingestRes.httpStatus).toBe(202);
      expect(ingestRes.body.acceptedTrees).toBe(3);
    });

    await stepCheck("B 的 MessageTree 只含本地节点，并回显 parentMessageId", async () => {
    const treeBView = await waitUntil(
      async () => {
        const r = await request.get(`/api/message-trees/${encodeURIComponent(msgB)}`);
        if (r.status() !== 200) {
          return null;
        }
        return (await r.json()) as MessageTreeResponse;
      },
      (data): data is MessageTreeResponse => data !== null,
      { description: `MessageTree ${msgB}` },
    );

    expect(treeBView.messageId).toBe(msgB);
    expect(treeBView.traceId).toBe(traceId);
    expect(treeBView.parentMessageId).toBe(msgA);
    expect(treeBView.callerNodeId).toBe(aCallId);
    expect(treeBView.service).toBe(svcB);
    expect(treeBView.nodes.map((n) => n.nodeId).sort()).toEqual([bRootId, bCallId].sort());
    });

    await stepCheck("按 traceId 组装出 A 到 B 到 C", async () => {
    const assembled = await waitUntil(
      async () => {
        const r = await request.get(`/api/traces/${encodeURIComponent(traceId)}`);
        if (r.status() !== 200) {
          return null;
        }
        return (await r.json()) as TraceResponse;
      },
      (data): data is TraceResponse =>
        data !== null && Boolean(findTraceNode(data.roots, (n) => n.messageId === msgC && n.nodeId === cSqlId)),
      { description: `3-hop trace ${traceId}` },
    );

    expect(assembled.traceId).toBe(traceId);
    expect(assembled.expired).toBe(false);
    expect(assembled.missingTrees).toBe(0);
    expect(assembled.expiredTrees).toBe(0);

    const aCallNode = findTraceNode(assembled.roots, (n) => n.messageId === msgA && n.nodeId === aCallId);
    expect(aCallNode).toBeDefined();
    const bRootUnderA = aCallNode!.children.find((c) => c.messageId === msgB && c.nodeId === bRootId);
    expect(bRootUnderA).toBeDefined();
    expect(bRootUnderA!.treeRoot).toBe(true);

    const bCallNode = findTraceNode([bRootUnderA!], (n) => n.messageId === msgB && n.nodeId === bCallId);
    expect(bCallNode).toBeDefined();
    const cRootUnderB = bCallNode!.children.find((c) => c.messageId === msgC && c.nodeId === cRootId);
    expect(cRootUnderB).toBeDefined();
    expect(cRootUnderB!.treeRoot).toBe(true);
    expect(cRootUnderB!.children.some((c) => c.nodeId === cSqlId)).toBe(true);
    });

    await stepCheck("用 C 的 messageId 反查整条 Trace，并记下 focusMessageId", async () => {
    const byMsgRes = await request.get(`/api/traces/${encodeURIComponent(msgC)}`);
    expect(byMsgRes.status()).toBe(200);
    const byMsg = (await byMsgRes.json()) as TraceResponse;
    expect(byMsg.traceId).toBe(traceId);
    expect(byMsg.focusMessageId).toBe(msgC);
    expect(findTraceNode(byMsg.roots, (n) => n.messageId === msgA)).toBeDefined();
    expect(findTraceNode(byMsg.roots, (n) => n.messageId === msgC)).toBeDefined();
    });
  });

  test("同 callerNodeId 冲突按 (parentMessageId, callerNodeId) 精确挂载、MISSING 占位与无 parentMessageId 兼容兜底", async ({
    request,
  }) => {
    await ensureSafeCurrentHourWindow();
    const [baseTs] = safeCurrentHourTimestamps(1);

    // Part A: A 与 B 恰好使用相同的 CALL nodeId（碰撞），同时 A 还调用一个未上报的缺失服务
    const svcA = uniqueService("col-a");
    const svcB = uniqueService("col-b");
    const svcC = uniqueService("col-c");
    const svcMissing = uniqueService("col-missing");

    const traceId = randomTraceId();
    const sharedCallNodeId = randomNodeId(); // 刻意在 A 与 B 中复用同一 nodeId
    const aRootId = randomNodeId();
    const aCallMissingId = randomNodeId();
    const bRootId = randomNodeId();
    const cRootId = randomNodeId();

    const msgA = messageIdOf(traceId, aRootId);
    const msgB = messageIdOf(traceId, bRootId);
    const msgC = messageIdOf(traceId, cRootId);

    const resA = await ingestTrees(request, [
      buildTree({
        serviceName: svcA,
        instanceId: "a-1",
        traceId,
        messageId: msgA,
        nodes: [
          txNode({ nodeId: aRootId, category: "URL", name: "/entry", timestamp: baseTs, durationMs: 150 }),
          txNode({
            nodeId: sharedCallNodeId,
            parentNodeId: aRootId,
            category: "CALL",
            name: "CALL B",
            timestamp: baseTs + 5,
            durationMs: 100,
            remoteCall: { downstreamService: svcB, callType: "HTTP", status: "0" },
          }),
          txNode({
            nodeId: aCallMissingId,
            parentNodeId: aRootId,
            category: "CALL",
            name: "CALL Missing",
            timestamp: baseTs + 110,
            durationMs: 20,
            remoteCall: { downstreamService: svcMissing, callType: "HTTP", status: "0" },
          }),
        ],
      }),
      buildTree({
        serviceName: svcB,
        instanceId: "b-1",
        traceId,
        messageId: msgB,
        parentMessageId: msgA,
        callerNodeId: sharedCallNodeId,
        nodes: [
          txNode({ nodeId: bRootId, category: "URL", name: "/b", timestamp: baseTs + 10, durationMs: 80 }),
          txNode({
            nodeId: sharedCallNodeId, // 与 A 的 CALL 节点同 ID
            parentNodeId: bRootId,
            category: "CALL",
            name: "CALL C",
            timestamp: baseTs + 15,
            durationMs: 50,
            remoteCall: { downstreamService: svcC, callType: "RPC", status: "0" },
          }),
        ],
      }),
      buildTree({
        serviceName: svcC,
        instanceId: "c-1",
        traceId,
        messageId: msgC,
        parentMessageId: msgB,
        callerNodeId: sharedCallNodeId,
        nodes: [
          txNode({ nodeId: cRootId, category: "URL", name: "/c", timestamp: baseTs + 20, durationMs: 30 }),
        ],
      }),
    ]);
    expect(resA.httpStatus).toBe(202);
    expect(resA.body.acceptedTrees).toBe(3);

    const colTrace = await waitUntil(
      async () => {
        const r = await request.get(`/api/traces/${encodeURIComponent(traceId)}`);
        if (r.status() !== 200) {
          return null;
        }
        return (await r.json()) as TraceResponse;
      },
      (data): data is TraceResponse =>
        data !== null && Boolean(findTraceNode(data.roots, (n) => n.messageId === msgC)),
      { description: `colliding callerNodeId trace ${traceId}` },
    );

    await stepCheck("相同 callerNodeId 时 C 挂在 B 下，缺失下游生成 MISSING", async () => {
    // 验证 A.sharedCallNodeId 下只挂 B（不误挂 C）
    const aCall = findTraceNode(colTrace.roots, (n) => n.messageId === msgA && n.nodeId === sharedCallNodeId);
    expect(aCall).toBeDefined();
    expect(aCall!.children.some((c) => c.messageId === msgB && c.nodeId === bRootId)).toBe(true);
    expect(aCall!.children.some((c) => c.messageId === msgC)).toBe(false);

    // 验证 B.sharedCallNodeId 下精确挂 C
    const bCall = findTraceNode(colTrace.roots, (n) => n.messageId === msgB && n.nodeId === sharedCallNodeId);
    expect(bCall).toBeDefined();
    expect(bCall!.children.some((c) => c.messageId === msgC && c.nodeId === cRootId)).toBe(true);

    // 验证未上报的下游在对应 CALL 节点下生成 MISSING 占位节点
    expect(colTrace.missingTrees).toBeGreaterThanOrEqual(1);
    const missingCall = findTraceNode(colTrace.roots, (n) => n.messageId === msgA && n.nodeId === aCallMissingId);
    expect(missingCall).toBeDefined();
    const placeholder = missingCall!.children.find((c) => c.availability === "MISSING");
    expect(placeholder).toBeDefined();
    expect(placeholder!.service).toBe(svcMissing);
    });

    await stepCheck("没有 parentMessageId 时仍能按 callerNodeId 挂上下游", async () => {
    const legacyTraceId = randomTraceId();
    const legacyUpRoot = randomNodeId();
    const legacyCallId = randomNodeId();
    const legacyDownRoot = randomNodeId();
    const legacyUpMsg = messageIdOf(legacyTraceId, legacyUpRoot);
    const legacyDownMsg = messageIdOf(legacyTraceId, legacyDownRoot);
    const svcLegacyUp = uniqueService("legacy-up");
    const svcLegacyDown = uniqueService("legacy-down");

    const legacyRes = await ingestTrees(request, [
      buildTree({
        serviceName: svcLegacyUp,
        instanceId: "lu-1",
        traceId: legacyTraceId,
        messageId: legacyUpMsg,
        nodes: [
          txNode({ nodeId: legacyUpRoot, category: "URL", name: "/legacy-up", timestamp: baseTs, durationMs: 60 }),
          txNode({
            nodeId: legacyCallId,
            parentNodeId: legacyUpRoot,
            category: "CALL",
            name: "CALL legacy-down",
            timestamp: baseTs + 5,
            durationMs: 40,
            remoteCall: { downstreamService: svcLegacyDown, callType: "HTTP", status: "0" },
          }),
        ],
      }),
      buildTree({
        serviceName: svcLegacyDown,
        instanceId: "ld-1",
        traceId: legacyTraceId,
        messageId: legacyDownMsg,
        // 刻意不填 parentMessageId，验证向后兼容回退
        callerNodeId: legacyCallId,
        nodes: [
          txNode({ nodeId: legacyDownRoot, category: "URL", name: "/legacy-down", timestamp: baseTs + 10, durationMs: 25 }),
        ],
      }),
    ]);
    expect(legacyRes.httpStatus).toBe(202);
    expect(legacyRes.body.acceptedTrees).toBe(2);

    const legacyTrace = await waitUntil(
      async () => {
        const r = await request.get(`/api/traces/${encodeURIComponent(legacyTraceId)}`);
        if (r.status() !== 200) {
          return null;
        }
        return (await r.json()) as TraceResponse;
      },
      (data): data is TraceResponse =>
        data !== null && Boolean(findTraceNode(data.roots, (n) => n.messageId === legacyDownMsg)),
      { description: `legacy fallback trace ${legacyTraceId}` },
    );

    const legacyCallNode = findTraceNode(
      legacyTrace.roots,
      (n) => n.messageId === legacyUpMsg && n.nodeId === legacyCallId,
    );
    expect(legacyCallNode?.children.some((c) => c.messageId === legacyDownMsg)).toBe(true);
    });
  });
});
