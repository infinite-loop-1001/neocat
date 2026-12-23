import { expect, test } from "@playwright/test";
import { ingestTrees } from "../../helpers/ingest-client.js";
import { stepCheck } from "../../helpers/step-evidence.js";
import { waitUntil } from "../../helpers/poll.js";
import { buildTree, txNode, uniqueService, type BuiltTree } from "../../helpers/proto.js";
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

interface ServiceSummary {
  name: string;
  instances: string[];
}

interface SeriesPoint {
  bucketStart: number;
  bucketEnd: number;
  value: number | null;
  quality: string;
  coveredSeconds: number;
  realtime: boolean;
  partial: boolean;
}

interface SeriesResponse {
  service: string;
  kind: string;
  type: string;
  name: string;
  stat: string;
  bucketSeconds: number;
  points: SeriesPoint[];
}

interface SampleRow {
  messageId: string;
  timestamp: number;
  durationMs: number;
  status: string;
  summary: string;
  traceAvailable: boolean;
}

async function ingestInChunks(
  request: Parameters<typeof ingestTrees>[0],
  trees: BuiltTree[],
  chunkSize = 50,
): Promise<void> {
  for (let i = 0; i < trees.length; i += chunkSize) {
    const chunk = trees.slice(i, i + chunkSize);
    const res = await ingestTrees(request, chunk);
    expect(res.httpStatus).toBe(202);
    expect(res.body.status).toBe("ACCEPTED");
    expect(res.body.acceptedTrees).toBe(chunk.length);
  }
}

test.describe("02 Transaction Weighted Stats, Series & Sampling", () => {
  test("多实例加权合并算术精确 + 服务/实例自动发现 + 趋势桶与实例隔离", async ({ request }) => {
    const { hourStartMs } = await ensureSafeCurrentHourWindow();
    const svc = uniqueService("tx-math");
    const txName = "/e2e/orders";
    const timestamps = safeCurrentHourTimestamps(100, 10);

    // inst-a: 80 × 100ms（4 失败）; inst-b: 20 × 500ms（6 失败）
    // 加权精确值：total=100, failures=10, failureRate=0.1, min=100, max=500, avg=180, tp50=100, tp90=500, tp95=500
    // 若误用简单平均则会错算成 avg=300、failureRate=0.175
    const trees: BuiltTree[] = [];
    for (let i = 0; i < 80; i++) {
      const failed = i < 4;
      trees.push(
        buildTree({
          serviceName: svc,
          instanceId: "inst-a",
          nodes: [
            txNode({
              category: "URL",
              name: txName,
              timestamp: timestamps[i],
              durationMs: 100,
              status: failed ? "ERROR" : "0",
            }),
          ],
        }),
      );
    }
    for (let i = 0; i < 20; i++) {
      const failed = i < 6;
      trees.push(
        buildTree({
          serviceName: svc,
          instanceId: "inst-b",
          nodes: [
            txNode({
              category: "URL",
              name: txName,
              timestamp: timestamps[80 + i],
              durationMs: 500,
              status: failed ? "ERROR" : "0",
            }),
          ],
        }),
      );
    }

    await stepCheck("分批上报 100 条 Transaction", async () => {
      await ingestInChunks(request, trees, 50);
    });

    await stepCheck("Type 层加权结果为 total=100、failures=10、avg=180", async () => {
    const typeRows = await waitUntil(
      async () => {
        const res = await request.get(
          `/api/reports/transaction/types?service=${encodeURIComponent(svc)}&range=RECENT_1H`,
        );
        expect(res.status()).toBe(200);
        return (await res.json()) as TableRow[];
      },
      (rows) => rows.some((r) => r.type === "URL" && r.total === 100),
      { description: `transaction/types total=100 for ${svc}` },
    );

    const urlType = typeRows.find((r) => r.type === "URL")!;
    expect(urlType.total).toBe(100);
    expect(urlType.failures).toBe(10);
    expect(Number(urlType.failureRate)).toBeCloseTo(0.1, 5);
    expect(urlType.min).toBe(100);
    expect(urlType.max).toBe(500);
    expect(Number(urlType.avg)).toBeCloseTo(180, 3);
    expect(Number(urlType.tp50)).toBeCloseTo(100, 3);
    expect(Number(urlType.tp90)).toBeCloseTo(500, 3);
    expect(Number(urlType.tp95)).toBeCloseTo(500, 3);
    expect(Number(urlType.tp99)).toBeCloseTo(500, 3);
    expect(Number(urlType.qps)).toBeGreaterThan(0);
    });

    await stepCheck("Name 层与 Type 层的次数、失败数和平均值一致", async () => {
    const nameRes = await request.get(
      `/api/reports/transaction/names?service=${encodeURIComponent(svc)}&type=URL&range=RECENT_1H`,
    );
    expect(nameRes.status()).toBe(200);
    const nameRows = (await nameRes.json()) as TableRow[];
    const orderRow = nameRows.find((r) => r.name === txName);
    expect(orderRow).toBeDefined();
    expect(orderRow!.total).toBe(100);
    expect(orderRow!.failures).toBe(10);
    expect(Number(orderRow!.failureRate)).toBeCloseTo(0.1, 5);
    expect(Number(orderRow!.avg)).toBeCloseTo(180, 3);
    });

    await stepCheck("服务目录发现 inst-a 和 inst-b", async () => {
    const toMs = Date.now() + 2_000;
    const servicesRes = await request.get(
      `/api/services?kind=TRANSACTION&from=${hourStartMs}&to=${toMs}`,
    );
    expect(servicesRes.status()).toBe(200);
    const services = (await servicesRes.json()) as ServiceSummary[];
    const foundSvc = services.find((s) => s.name === svc);
    expect(foundSvc).toBeDefined();
    expect(foundSvc!.instances).toEqual(expect.arrayContaining(["inst-a", "inst-b"]));
    expect(foundSvc!.instances).toHaveLength(2);

    const instancesRes = await request.get(
      `/api/services/${encodeURIComponent(svc)}/instances?kind=TRANSACTION&from=${hourStartMs}&to=${toMs}`,
    );
    expect(instancesRes.status()).toBe(200);
    const instances = (await instancesRes.json()) as string[];
    expect(instances).toEqual(expect.arrayContaining(["inst-a", "inst-b"]));
    });

    await stepCheck("趋势桶左闭右开，空桶是 null，合计 Hits=100", async () => {
    const seriesRes = await request.get(
      `/api/reports/series?service=${encodeURIComponent(svc)}&kind=TRANSACTION&type=URL&name=${encodeURIComponent(txName)}&stat=HITS&range=RECENT_1H&bucket=60`,
    );
    expect(seriesRes.status()).toBe(200);
    const series = (await seriesRes.json()) as SeriesResponse;
    expect(series.bucketSeconds).toBe(60);
    expect(series.points.length).toBeGreaterThan(1);

    for (let i = 0; i < series.points.length; i++) {
      const p = series.points[i];
      expect(p.bucketEnd - p.bucketStart).toBe(60_000);
      if (i > 0) {
        expect(p.bucketStart).toBe(series.points[i - 1].bucketEnd);
      }
      if (p.quality === "NO_DATA") {
        expect(p.value).toBeNull();
      }
    }

    const totalHits = series.points.reduce((acc, p) => acc + (p.value === null ? 0 : Number(p.value)), 0);
    expect(totalHits).toBe(100);
    expect(series.points.some((p) => p.value === null)).toBe(true);
    });

    await stepCheck("按实例筛选后 inst-a 为 80 次、inst-b 平均 500ms", async () => {
    const instARes = await request.get(
      `/api/reports/series?service=${encodeURIComponent(svc)}&kind=TRANSACTION&type=URL&name=${encodeURIComponent(txName)}&stat=HITS&range=RECENT_1H&bucket=60&instances=inst-a`,
    );
    expect(instARes.status()).toBe(200);
    const instASeries = (await instARes.json()) as SeriesResponse;
    const instAHits = instASeries.points.reduce((acc, p) => acc + (p.value === null ? 0 : Number(p.value)), 0);
    expect(instAHits).toBe(80);

    const instBRes = await request.get(
      `/api/reports/series?service=${encodeURIComponent(svc)}&kind=TRANSACTION&type=URL&name=${encodeURIComponent(txName)}&stat=AVG&range=RECENT_1H&bucket=60&instances=inst-b`,
    );
    expect(instBRes.status()).toBe(200);
    const instBSeries = (await instBRes.json()) as SeriesResponse;
    const nonNullB = instBSeries.points.filter((p) => p.value !== null);
    expect(nonNullB.length).toBeGreaterThan(0);
    for (const p of nonNullB) {
      expect(Number(p.value)).toBeCloseTo(500, 3);
    }
    });
  });

  test("上报 35 条取样仅返回最新 30 条、严格按事件时间降序且 traceAvailable=true", async ({
    request,
  }) => {
    await ensureSafeCurrentHourWindow();
    const svc = uniqueService("tx-sample");
    const txName = "/e2e/sample-list";
    const timestamps = safeCurrentHourTimestamps(35, 25);

    const trees: BuiltTree[] = timestamps.map((ts, idx) =>
      buildTree({
        serviceName: svc,
        instanceId: "inst-sample",
        nodes: [
          txNode({
            category: "URL",
            name: txName,
            timestamp: ts,
            durationMs: 10 + idx,
          }),
        ],
      }),
    );

    await stepCheck("上报 35 条取样", async () => {
      await ingestInChunks(request, trees, 35);
    });

    await stepCheck("只返回最新 30 条，按事件时间降序且 traceAvailable=true", async () => {
    const samples = await waitUntil(
      async () => {
        const res = await request.get(
          `/api/reports/samples?service=${encodeURIComponent(svc)}&kind=TRANSACTION&type=URL&name=${encodeURIComponent(txName)}&range=RECENT_1H`,
        );
        expect(res.status()).toBe(200);
        return (await res.json()) as SampleRow[];
      },
      (list) => Array.isArray(list) && list.length === 30,
      { description: `30 samples for ${svc}` },
    );

    expect(samples).toHaveLength(30);
    for (let i = 0; i < samples.length; i++) {
      expect(samples[i].traceAvailable).toBe(true);
      if (i > 0) {
        expect(samples[i - 1].timestamp).toBeGreaterThan(samples[i].timestamp);
      }
    }

    // 校验返回的是最新的 30 条（最早的 5 条已被挤出）
    const expectedNewest30 = new Set(trees.slice(5).map((t) => t.messageId));
    const oldest5 = new Set(trees.slice(0, 5).map((t) => t.messageId));
    for (const sample of samples) {
      expect(expectedNewest30.has(sample.messageId)).toBe(true);
      expect(oldest5.has(sample.messageId)).toBe(false);
    }
    });
  });
});
