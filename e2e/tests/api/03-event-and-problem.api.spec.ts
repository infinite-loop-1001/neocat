import { expect, test } from "@playwright/test";
import { ingestTrees } from "../../helpers/ingest-client.js";
import { stepCheck } from "../../helpers/step-evidence.js";
import { waitUntil } from "../../helpers/poll.js";
import {
  buildTree,
  eventNode,
  txNode,
  uniqueService,
} from "../../helpers/proto.js";
import { ensureSafeCurrentHourWindow, safeCurrentHourTimestamps } from "../../helpers/time.js";

interface TableRow {
  type: string;
  name: string;
  total: number;
  failures: number;
  failureRate: number | null;
  qps: number | null;
  min: number | null;
  max: number | null;
  avg: number | null;
  tp50: number | null;
  tp90: number | null;
  tp95: number | null;
  tp99: number | null;
  tp999: number | null;
  tp9999: number | null;
}

interface PlatformProfile {
  slow: {
    url: number;
    sql: number;
    call: number;
    cache: number;
  };
}

interface ProblemCategoryRow {
  category: string;
  total: number;
  supportsPercentile: boolean;
}

interface ProblemNameRow {
  name: string;
  total: number;
  tp99: number | null;
}

interface SeriesResponse {
  points: Array<{ value: number | null }>;
}

test.describe("03 Event & Problem Classification", () => {
  test("Event 只计次数与失败率，所有耗时与分位字段恒为 null", async ({ request }) => {
    const svc = uniqueService("event");
    await stepCheck("上报 5 条 Event，其中 1 条失败，并被接受", async () => {
      await ensureSafeCurrentHourWindow();
      const ts = safeCurrentHourTimestamps(5, 20);
      const trees = ts.map((t, idx) =>
        buildTree({
          serviceName: svc,
          instanceId: "inst-ev",
          nodes: [
            eventNode({
              category: "business",
              name: "order.paid",
              timestamp: t,
              status: idx === 0 ? "ERROR" : "0",
              exception:
                idx === 0
                  ? { exceptionName: "PaymentDeclinedException", exceptionMessage: "insufficient balance" }
                  : undefined,
            }),
          ],
        }),
      );
      const res = await ingestTrees(request, trees);
      expect(res.httpStatus).toBe(202);
      expect(res.body.acceptedTrees).toBe(5);
    });

    await stepCheck("Type 层 total=5、failures=1，耗时和分位全是 null", async () => {
      const typeRows = await waitUntil(
        async () => {
          const r = await request.get(
            `/api/reports/event/types?service=${encodeURIComponent(svc)}&range=RECENT_1H`,
          );
          expect(r.status()).toBe(200);
          return (await r.json()) as TableRow[];
        },
        (rows) => rows.some((row) => row.type === "business" && row.total === 5),
        { description: `event/types total=5 for ${svc}` },
      );

      const bizType = typeRows.find((r) => r.type === "business")!;
      expect(bizType.total).toBe(5);
      expect(bizType.failures).toBe(1);
      expect(Number(bizType.failureRate)).toBeCloseTo(0.2, 5);
      expect(bizType.min).toBeNull();
      expect(bizType.max).toBeNull();
      expect(bizType.avg).toBeNull();
      expect(bizType.tp50).toBeNull();
      expect(bizType.tp90).toBeNull();
      expect(bizType.tp95).toBeNull();
      expect(bizType.tp99).toBeNull();
      expect(bizType.tp999).toBeNull();
      expect(bizType.tp9999).toBeNull();
    });

    await stepCheck("Name 层 order.paid 次数与失败数一致，且没有耗时", async () => {
      const nameRes = await request.get(
        `/api/reports/event/names?service=${encodeURIComponent(svc)}&type=business&range=RECENT_1H`,
      );
      expect(nameRes.status()).toBe(200);
      const nameRows = (await nameRes.json()) as TableRow[];
      const paidRow = nameRows.find((r) => r.name === "order.paid");
      expect(paidRow).toBeDefined();
      expect(paidRow!.total).toBe(5);
      expect(paidRow!.failures).toBe(1);
      expect(paidRow!.min).toBeNull();
      expect(paidRow!.max).toBeNull();
      expect(paidRow!.avg).toBeNull();
      expect(paidRow!.tp99).toBeNull();
    });
  });

  test("Problem 五类动态慢阈值严格大于边界、慢且异常双重归类与异常名聚合", async ({ request }) => {
    let slow!: PlatformProfile["slow"];
    await stepCheck("进入当前小时并读取平台慢阈值，不修改全局配置", async () => {
      await ensureSafeCurrentHourWindow();
      const platformRes = await request.get("/api/platform");
      expect(platformRes.status()).toBe(200);
      slow = ((await platformRes.json()) as PlatformProfile).slow;
    });

    const svc = uniqueService("problem");
    const ts = safeCurrentHourTimestamps(13, 20);
    let idx = 0;

    const trees = [
      // URL: threshold - 1（不慢）、threshold（等值不慢）、threshold + 1（慢）、threshold + 50 + ERROR（慢且异常双重归类）
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "URL", name: "/e2e/url-boundary", timestamp: ts[idx++], durationMs: Math.max(0, slow.url - 1) })],
      }),
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "URL", name: "/e2e/url-boundary", timestamp: ts[idx++], durationMs: slow.url })],
      }),
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "URL", name: "/e2e/url-boundary", timestamp: ts[idx++], durationMs: slow.url + 1 })],
      }),
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [
          txNode({
            category: "URL",
            name: "/e2e/url-boundary",
            timestamp: ts[idx++],
            durationMs: slow.url + 50,
            status: "ERROR",
            exception: { exceptionName: "TimeoutException", exceptionMessage: "upstream timeout" },
          }),
        ],
      }),
      // SQL: threshold（不慢）与 threshold + 10（慢）
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "SQL", name: "SELECT orders", timestamp: ts[idx++], durationMs: slow.sql })],
      }),
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "SQL", name: "SELECT orders", timestamp: ts[idx++], durationMs: slow.sql + 10 })],
      }),
      // CALL: threshold（不慢）与 threshold + 10（慢）
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "CALL", name: "rpc.pay", timestamp: ts[idx++], durationMs: slow.call })],
      }),
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "CALL", name: "rpc.pay", timestamp: ts[idx++], durationMs: slow.call + 10 })],
      }),
      // CACHE: threshold（不慢）与 threshold + 10（慢）
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "CACHE", name: "redis.get", timestamp: ts[idx++], durationMs: slow.cache })],
      }),
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [txNode({ category: "CACHE", name: "redis.get", timestamp: ts[idx++], durationMs: slow.cache + 10 })],
      }),
      // 不同节点名但相同异常名（TimeoutException）应合并计数：1(URL) + 2(Event) = 3
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [
          eventNode({
            category: "business",
            name: "step.a",
            timestamp: ts[idx++],
            status: "ERROR",
            exception: { exceptionName: "TimeoutException", exceptionMessage: "timeout a" },
          }),
        ],
      }),
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [
          eventNode({
            category: "business",
            name: "step.b",
            timestamp: ts[idx++],
            status: "ERROR",
            exception: { exceptionName: "TimeoutException", exceptionMessage: "timeout b" },
          }),
        ],
      }),
      // 另一异常名 IllegalStateException = 1
      buildTree({
        serviceName: svc,
        instanceId: "inst-p",
        nodes: [
          eventNode({
            category: "business",
            name: "step.c",
            timestamp: ts[idx++],
            status: "ERROR",
            exception: { exceptionName: "IllegalStateException", exceptionMessage: "bad state" },
          }),
        ],
      }),
    ];

    await stepCheck("边界样本全部被接受", async () => {
      const ingestRes = await ingestTrees(request, trees);
      expect(ingestRes.httpStatus).toBe(202);
      expect(ingestRes.body.acceptedTrees).toBe(trees.length);
    });

    await stepCheck("五类计数正确，只有慢类支持分位", async () => {
    const categories = await waitUntil(
      async () => {
        const res = await request.get(
          `/api/reports/problem/categories?service=${encodeURIComponent(svc)}&range=RECENT_1H`,
        );
        expect(res.status()).toBe(200);
        return (await res.json()) as ProblemCategoryRow[];
      },
      (rows) => {
        const byCat = new Map(rows.map((r) => [r.category, r.total]));
        return (
          byCat.get("EXCEPTION") === 4 &&
          byCat.get("SLOW_URL") === 2 &&
          byCat.get("SLOW_SQL") === 1 &&
          byCat.get("SLOW_CALL") === 1 &&
          byCat.get("SLOW_CACHE") === 1
        );
      },
      { description: `all 5 problem categories for ${svc}` },
    );

    const byCategory = new Map(categories.map((c) => [c.category, c]));
    expect(byCategory.get("EXCEPTION")?.supportsPercentile).toBe(false);
    expect(byCategory.get("SLOW_URL")?.supportsPercentile).toBe(true);
    expect(byCategory.get("SLOW_SQL")?.supportsPercentile).toBe(true);
    expect(byCategory.get("SLOW_CALL")?.supportsPercentile).toBe(true);
    expect(byCategory.get("SLOW_CACHE")?.supportsPercentile).toBe(true);
    });

    await stepCheck("异常按 exceptionName 聚合，tp99 为 null", async () => {
    const exNamesRes = await request.get(
      `/api/reports/problem/names?service=${encodeURIComponent(svc)}&category=EXCEPTION&range=RECENT_1H`,
    );
    expect(exNamesRes.status()).toBe(200);
    const exNames = (await exNamesRes.json()) as ProblemNameRow[];
    const timeoutRow = exNames.find((r) => r.name === "TimeoutException");
    const illegalRow = exNames.find((r) => r.name === "IllegalStateException");
    expect(timeoutRow?.total).toBe(3);
    expect(timeoutRow?.tp99).toBeNull();
    expect(illegalRow?.total).toBe(1);
    expect(illegalRow?.tp99).toBeNull();
    });

    await stepCheck("慢 URL 按 Name 聚合，tp99 不低于阈值加 1", async () => {
    const slowUrlRes = await request.get(
      `/api/reports/problem/names?service=${encodeURIComponent(svc)}&category=SLOW_URL&range=RECENT_1H`,
    );
    expect(slowUrlRes.status()).toBe(200);
    const slowUrlNames = (await slowUrlRes.json()) as ProblemNameRow[];
    const urlBoundary = slowUrlNames.find((r) => r.name === "/e2e/url-boundary");
    expect(urlBoundary?.total).toBe(2);
    expect(urlBoundary?.tp99).not.toBeNull();
    expect(Number(urlBoundary!.tp99)).toBeGreaterThanOrEqual(slow.url + 1);
    });

    await stepCheck("异常类的 TP99 趋势不产出耗时数值", async () => {
    const exTp99Res = await request.get(
      `/api/reports/series?service=${encodeURIComponent(svc)}&kind=PROBLEM&type=EXCEPTION&name=TimeoutException&stat=TP99&range=RECENT_1H`,
    );
    expect([200, 400]).toContain(exTp99Res.status());
    if (exTp99Res.status() === 200) {
      const series = (await exTp99Res.json()) as SeriesResponse;
      expect(series.points.every((p) => p.value === null)).toBe(true);
    }
    });
  });
});
