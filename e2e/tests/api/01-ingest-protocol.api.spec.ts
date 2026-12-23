import { expect, test } from "@playwright/test";
import { e2eConfig } from "../../helpers/e2e-config.js";
import { ingestTrees, sendRawIngest } from "../../helpers/ingest-client.js";
import { stepCheck } from "../../helpers/step-evidence.js";
import { waitUntil } from "../../helpers/poll.js";
import {
  buildTree,
  randomNodeId,
  txNode,
  uniqueService,
} from "../../helpers/proto.js";
import { ensureSafeCurrentHourWindow, safeCurrentHourTimestamp } from "../../helpers/time.js";

interface TableRow {
  type: string;
  name: string;
  total: number;
  failures: number;
}

interface QueueStatsResponse {
  capacity: number;
  size: number;
  droppedTotal: number;
  watermark: number;
}

test.describe("01 Ingest Protocol & Idempotency", () => {
  test("明文与 Gzip Protobuf 上报均返回 202 ACCEPTED，且队列水位接口可读", async ({ request }) => {
    await stepCheck("进入当前小时的安全时间窗", async () => {
      await ensureSafeCurrentHourWindow();
    });
    const svc = uniqueService("ingest-ok");
    const ts = safeCurrentHourTimestamp();

    await stepCheck("明文 Protobuf 返回 202 ACCEPTED", async () => {
      const plainTree = buildTree({
        serviceName: svc,
        instanceId: "inst-plain",
        nodes: [txNode({ category: "URL", name: "/e2e/plain", timestamp: ts, durationMs: 25 })],
      });
      const plainRes = await ingestTrees(request, [plainTree], { gzip: false });
      expect(plainRes.httpStatus).toBe(202);
      expect(plainRes.body.status).toBe("ACCEPTED");
      expect(plainRes.body.acceptedTrees).toBe(1);
      expect(plainRes.body.rejectedTrees).toBe(0);
    });

    await stepCheck("Gzip Protobuf 返回 202 ACCEPTED", async () => {
      const gzipTree = buildTree({
        serviceName: svc,
        instanceId: "inst-gzip",
        nodes: [txNode({ category: "URL", name: "/e2e/gzip", timestamp: ts + 10, durationMs: 35 })],
      });
      const gzipRes = await ingestTrees(request, [gzipTree], { gzip: true });
      expect(gzipRes.httpStatus).toBe(202);
      expect(gzipRes.body.status).toBe("ACCEPTED");
      expect(gzipRes.body.acceptedTrees).toBe(1);
    });

    await stepCheck("队列水位接口可读，水位在 0 到 1", async () => {
      const statsRes = await request.get("/api/v1/ingest/stats");
      expect(statsRes.status()).toBe(200);
      const stats = (await statsRes.json()) as QueueStatsResponse;
      expect(stats.capacity).toBeGreaterThan(0);
      expect(stats.size).toBeGreaterThanOrEqual(0);
      expect(stats.droppedTotal).toBeGreaterThanOrEqual(0);
      expect(stats.watermark).toBeGreaterThanOrEqual(0);
      expect(stats.watermark).toBeLessThanOrEqual(1);
    });
  });

  test("同 messageId 同内容重传幂等（202 DUPLICATE 且报表计数不翻倍）", async ({ request }) => {
    await stepCheck("进入当前小时的安全时间窗", async () => {
      await ensureSafeCurrentHourWindow();
    });
    const svc = uniqueService("ingest-dup");
    const ts = safeCurrentHourTimestamp();
    const tree = buildTree({
      serviceName: svc,
      instanceId: "inst-1",
      nodes: [txNode({ category: "URL", name: "/e2e/idempotent", timestamp: ts, durationMs: 42 })],
    });

    await stepCheck("首次上报返回 202 ACCEPTED", async () => {
      const first = await ingestTrees(request, [tree]);
      expect(first.httpStatus).toBe(202);
      expect(first.body.status).toBe("ACCEPTED");
      expect(first.body.acceptedTrees).toBe(1);
    });

    await stepCheck("相同内容重传返回 202 DUPLICATE", async () => {
      const duplicate = await ingestTrees(request, [tree]);
      expect(duplicate.httpStatus).toBe(202);
      expect(duplicate.body.status).toBe("DUPLICATE");
      expect(duplicate.body.duplicateTrees).toBe(1);
      expect(duplicate.body.acceptedTrees).toBe(0);
    });

    await stepCheck("Transaction 报表只计 1 次，失败数为 0", async () => {
      const rows = await waitUntil(
        async () => {
          const res = await request.get(`/api/reports/transaction/types?service=${encodeURIComponent(svc)}&range=RECENT_1H`);
          expect(res.status()).toBe(200);
          return (await res.json()) as TableRow[];
        },
        (list) => list.some((r) => r.type === "URL" && r.total >= 1),
        { description: `idempotent URL row for ${svc}` },
      );
      const urlRow = rows.find((r) => r.type === "URL");
      expect(urlRow?.total).toBe(1);
      expect(urlRow?.failures).toBe(0);
    });
  });

  test("同 messageId 异内容冲突返回 409 / 60006（ID_CONFLICT）", async ({ request }) => {
    await stepCheck("进入当前小时的安全时间窗", async () => {
      await ensureSafeCurrentHourWindow();
    });
    const svc = uniqueService("ingest-conflict");
    const ts = safeCurrentHourTimestamp();
    const tree1 = buildTree({
      serviceName: svc,
      instanceId: "inst-1",
      nodes: [txNode({ category: "URL", name: "/e2e/conflict", timestamp: ts, durationMs: 50 })],
    });

    await stepCheck("第一份内容返回 202 ACCEPTED", async () => {
      const first = await ingestTrees(request, [tree1]);
      expect(first.httpStatus).toBe(202);
      expect(first.body.status).toBe("ACCEPTED");
    });

    await stepCheck("同一 messageId 换耗时后返回 409 / 60006", async () => {
      const tree2 = buildTree({
        serviceName: svc,
        instanceId: "inst-1",
        traceId: tree1.traceId,
        messageId: tree1.messageId,
        treeTimestamp: tree1.treeTimestamp,
        nodes: [
          txNode({
            nodeId: tree1.nodes[0].nodeId,
            category: "URL",
            name: "/e2e/conflict",
            timestamp: ts,
            durationMs: 250,
          }),
        ],
      });
      const conflict = await ingestTrees(request, [tree2]);
      expect(conflict.httpStatus).toBe(409);
      expect(conflict.body.status).toBe("REJECTED");
      expect(conflict.body.code).toBe("60006");
    });
  });

  test("非法协议版本、畸形树结构、损坏二进制与损坏 Gzip 均返回 400", async ({ request }) => {
    await stepCheck("进入当前小时的安全时间窗", async () => {
      await ensureSafeCurrentHourWindow();
    });
    const svc = uniqueService("ingest-invalid");
    const ts = safeCurrentHourTimestamp();

    await stepCheck("不支持的协议版本返回 400 / 60001", async () => {
      const badVersionTree = buildTree({
        serviceName: svc,
        instanceId: "inst-1",
        nodes: [txNode({ category: "URL", name: "/e2e/v2", timestamp: ts, durationMs: 10 })],
      });
      const badVersion = await ingestTrees(request, [badVersionTree], { protocolVersion: "2.0" });
      expect(badVersion.httpStatus).toBe(400);
      expect(badVersion.body.status).toBe("REJECTED");
      expect(badVersion.body.code).toBe("60001");
    });

    await stepCheck("空节点树返回 400 / 60002", async () => {
      const emptyNodes = await ingestTrees(request, [
        {
          serviceName: svc,
          instanceId: "inst-1",
          messageId: `${randomNodeId()}-${randomNodeId()}`,
          treeTimestamp: ts,
          nodes: [],
        },
      ]);
      expect(emptyNodes.httpStatus).toBe(400);
      expect(emptyNodes.body.code).toBe("60002");
    });

    await stepCheck("缺失 serviceName 返回 400 / 60002", async () => {
      const blankService = await ingestTrees(request, [
        buildTree({
          serviceName: "",
          instanceId: "inst-1",
          nodes: [txNode({ category: "URL", name: "/e2e/no-svc", timestamp: ts, durationMs: 10 })],
        }),
      ]);
      expect(blankService.httpStatus).toBe(400);
      expect(blankService.body.code).toBe("60002");
    });

    await stepCheck("悬空 parentNodeId 返回 400 / 60002", async () => {
      const danglingParent = await ingestTrees(request, [
        buildTree({
          serviceName: svc,
          instanceId: "inst-1",
          nodes: [
            txNode({
              category: "URL",
              name: "/e2e/dangling",
              timestamp: ts,
              durationMs: 10,
              parentNodeId: "nonexistentparent",
            }),
          ],
        }),
      ]);
      expect(danglingParent.httpStatus).toBe(400);
      expect(danglingParent.body.code).toBe("60002");
    });

    await stepCheck("父子成环返回 400 / 60002", async () => {
      const nodeA = randomNodeId();
      const nodeB = randomNodeId();
      const cycleTree = await ingestTrees(request, [
        buildTree({
          serviceName: svc,
          instanceId: "inst-1",
          nodes: [
            txNode({ nodeId: nodeA, parentNodeId: nodeB, category: "URL", name: "/e2e/cycle-a", timestamp: ts, durationMs: 10 }),
            txNode({ nodeId: nodeB, parentNodeId: nodeA, category: "SQL", name: "SELECT 1", timestamp: ts, durationMs: 5 }),
          ],
        }),
      ]);
      expect(cycleTree.httpStatus).toBe(400);
      expect(cycleTree.body.code).toBe("60002");
    });

    await stepCheck("损坏的 Protobuf 二进制返回 400 / 60002", async () => {
      const corruptProto = await sendRawIngest(request, Buffer.from([0xff, 0xff, 0xff, 0x00, 0x7f]));
      expect(corruptProto.httpStatus).toBe(400);
      expect(corruptProto.body.code).toBe("60002");
    });

    await stepCheck("损坏的 Gzip 报文返回 400 / 60002", async () => {
      const corruptGzip = await sendRawIngest(request, Buffer.from("not-a-valid-gzip-stream"), {
        contentEncoding: "gzip",
      });
      expect(corruptGzip.httpStatus).toBe(400);
      expect(corruptGzip.body.code).toBe("60002");
    });

    await stepCheck("不支持的 Content-Encoding 返回 400 / 60002", async () => {
      const badEncoding = await sendRawIngest(request, Buffer.from("payload"), {
        contentEncoding: "br",
      });
      expect(badEncoding.httpStatus).toBe(400);
      expect(badEncoding.body.code).toBe("60002");
    });
  });

  test("迟到过期树（超出可接收小时窗口）返回 422 / 60005（TREE_EXPIRED）", async ({ request }) => {
    await stepCheck("超出接收窗口的树返回 422 / 60005", async () => {
      const svc = uniqueService("ingest-expired");
      const threeHoursAgo = Date.now() - 3 * 3_600_000;
      const expiredTree = buildTree({
        serviceName: svc,
        instanceId: "inst-1",
        treeTimestamp: threeHoursAgo,
        nodes: [txNode({ category: "URL", name: "/e2e/expired", timestamp: threeHoursAgo, durationMs: 20 })],
      });
      const res = await ingestTrees(request, [expiredTree]);
      expect(res.httpStatus).toBe(422);
      expect(res.body.status).toBe("REJECTED");
      expect(res.body.code).toBe("60005");
    });
  });

  test("上报鉴权与浏览器会话分离（无 Cookie 可上报；配置令牌时缺/错令牌返回 401）", async ({
    playwright,
    baseURL,
  }) => {
    await stepCheck("进入当前小时的安全时间窗", async () => {
      await ensureSafeCurrentHourWindow();
    });
    const anonRequest = await playwright.request.newContext({
      baseURL,
      storageState: { cookies: [], origins: [] },
    });

    try {
      await stepCheck("没有登录会话时 /api/me 返回 401", async () => {
        const meRes = await anonRequest.get("/api/me");
        expect(meRes.status()).toBe(401);
      });

      const svc = uniqueService("ingest-anon");
      const ts = safeCurrentHourTimestamp();
      await stepCheck("上报不依赖浏览器 Cookie，合法树返回 202", async () => {
        const validTree = buildTree({
          serviceName: svc,
          instanceId: "inst-anon",
          nodes: [txNode({ category: "URL", name: "/e2e/anon", timestamp: ts, durationMs: 12 })],
        });
        const okRes = await ingestTrees(anonRequest, [validTree]);
        expect(okRes.httpStatus).toBe(202);
        expect(okRes.body.status).toBe("ACCEPTED");
      });

      const configuredToken = e2eConfig.ingestToken;
      if (configuredToken) {
        await stepCheck("缺令牌与错令牌都返回 401 / 20001", async () => {
          const missingTokenTree = buildTree({
            serviceName: svc,
            instanceId: "inst-anon",
            nodes: [txNode({ category: "URL", name: "/e2e/no-token", timestamp: ts + 5, durationMs: 12 })],
          });
          const missingRes = await ingestTrees(anonRequest, [missingTokenTree], { token: null });
          expect(missingRes.httpStatus).toBe(401);
          expect(missingRes.body.status).toBe("REJECTED");
          expect(missingRes.body.code).toBe("20001");

          const wrongRes = await ingestTrees(anonRequest, [missingTokenTree], {
            token: `${configuredToken}-wrong`,
          });
          expect(wrongRes.httpStatus).toBe(401);
          expect(wrongRes.body.status).toBe("REJECTED");
          expect(wrongRes.body.code).toBe("20001");
        });
      }
    } finally {
      await anonRequest.dispose();
    }
  });
});
