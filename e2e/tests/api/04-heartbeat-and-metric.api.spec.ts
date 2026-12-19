import { expect, test } from "@playwright/test";
import { ingestTrees } from "../../helpers/ingest-client.js";
import { waitUntil } from "../../helpers/poll.js";
import {
  buildTree,
  heartbeatNode,
  metricNode,
  uniqueService,
} from "../../helpers/proto.js";
import {
  ensureSafeCurrentHourWindow,
  safeCurrentHourTimestamps,
  safeMinuteBucketTimestamps,
} from "../../helpers/time.js";

interface HeartbeatInstanceRow {
  instance: string;
  value: number | null;
}

interface HeartbeatSeriesResponse {
  service: string;
  metric: string;
  bucketSeconds: number;
  series: Array<{
    instance: string;
    points: Array<{
      bucketStart: number;
      bucketEnd: number;
      value: number | null;
      quality: string;
    }>;
  }>;
  mom: unknown;
}

interface MetricNameRow {
  name: string;
}

interface MetricLabelRow {
  key: string;
  values: string[];
}

interface MetricCountResponse {
  metric: string;
  bucketSeconds: number;
  points: Array<{
    bucketStart: number;
    bucketEnd: number;
    value: number | null;
    quality: string;
  }>;
}

function sumCounts(points: MetricCountResponse["points"]): number {
  return points.reduce((acc, p) => acc + (p.value === null ? 0 : Number(p.value)), 0);
}

test.describe("04 Heartbeat & Metric Semantics", () => {
  test("Heartbeat 20 项 JVM 指标编目与非法指标拒绝（400）", async ({ request }) => {
    const metricsRes = await request.get("/api/reports/heartbeat/metrics");
    expect(metricsRes.status()).toBe(200);
    const metrics = (await metricsRes.json()) as string[];
    expect(metrics).toHaveLength(20);
    expect(metrics).toEqual(
      expect.arrayContaining([
        "heap-used",
        "heap-max",
        "gc-count",
        "gc-time",
        "threads",
        "metaspace-used",
        "full-gc-count",
        "full-gc-time",
      ]),
    );

    const invalidRes = await request.get(
      "/api/reports/heartbeat/instances?service=e2e-nonexistent&metric=invalid-jvm-key&range=RECENT_1H",
    );
    expect(invalidRes.status()).toBe(400);
  });

  test("Heartbeat 同分钟重复上报取最后观测值、多实例隔离、缺字段为 null 不补 0 且无环比", async ({
    request,
  }) => {
    await ensureSafeCurrentHourWindow();
    const svc = uniqueService("hb");
    const { earlierTs, laterTs } = safeMinuteBucketTimestamps();

    const trees = [
      // inst-hb-1 第一次采样（不含 fullGcCount）
      buildTree({
        serviceName: svc,
        instanceId: "inst-hb-1",
        nodes: [
          heartbeatNode({
            timestamp: earlierTs,
            heartbeat: {
              heapUsedBytes: 100_000_000,
              gcCount: 3,
              threadCount: 20,
              presenceAware: true,
            },
          }),
        ],
      }),
      // inst-hb-1 同分钟第二次采样（应覆盖为最后值 240_000_000，且仍缺 fullGcCount）
      buildTree({
        serviceName: svc,
        instanceId: "inst-hb-1",
        nodes: [
          heartbeatNode({
            timestamp: laterTs,
            heartbeat: {
              heapUsedBytes: 240_000_000,
              gcCount: 7,
              threadCount: 25,
              presenceAware: true,
            },
          }),
        ],
      }),
      // inst-hb-2 独立采样（包含 fullGcCount = 2）
      buildTree({
        serviceName: svc,
        instanceId: "inst-hb-2",
        nodes: [
          heartbeatNode({
            timestamp: laterTs,
            heartbeat: {
              heapUsedBytes: 512_000_000,
              gcCount: 1,
              fullGcCount: 2,
              presenceAware: true,
            },
          }),
        ],
      }),
    ];

    const ingestRes = await ingestTrees(request, trees);
    expect(ingestRes.httpStatus).toBe(202);
    expect(ingestRes.body.acceptedTrees).toBe(3);

    // 1. heap-used：inst-hb-1 必须为最后观测值 240_000_000（非求和 340M，非首次 100M）
    const heapInstances = await waitUntil(
      async () => {
        const res = await request.get(
          `/api/reports/heartbeat/instances?service=${encodeURIComponent(svc)}&metric=heap-used&range=RECENT_1H`,
        );
        expect(res.status()).toBe(200);
        return (await res.json()) as HeartbeatInstanceRow[];
      },
      (rows) => {
        const byInst = new Map(rows.map((r) => [r.instance, r.value]));
        return Number(byInst.get("inst-hb-1")) === 240_000_000 && Number(byInst.get("inst-hb-2")) === 512_000_000;
      },
      { description: `heartbeat heap-used last values for ${svc}` },
    );

    expect(heapInstances).toHaveLength(2);

    // 2. full-gc-count：inst-hb-1 缺失字段必须为 null（绝不补 0），inst-hb-2 为 2
    const fullGcRes = await request.get(
      `/api/reports/heartbeat/instances?service=${encodeURIComponent(svc)}&metric=full-gc-count&range=RECENT_1H`,
    );
    expect(fullGcRes.status()).toBe(200);
    const fullGcRows = (await fullGcRes.json()) as HeartbeatInstanceRow[];
    const inst1FullGc = fullGcRows.find((r) => r.instance === "inst-hb-1");
    const inst2FullGc = fullGcRows.find((r) => r.instance === "inst-hb-2");
    expect(inst1FullGc).toBeDefined();
    expect(inst1FullGc!.value).toBeNull();
    expect(Number(inst2FullGc?.value)).toBe(2);

    // 3. 心跳趋势按实例独立序列展示，不合并不同 JVM，且 mom 恒为 null
    const hbSeriesRes = await request.get(
      `/api/reports/heartbeat/series?service=${encodeURIComponent(svc)}&metric=heap-used&range=RECENT_1H`,
    );
    expect(hbSeriesRes.status()).toBe(200);
    const hbSeries = (await hbSeriesRes.json()) as HeartbeatSeriesResponse;
    expect(hbSeries.mom).toBeNull();
    expect(hbSeries.series.map((s) => s.instance)).toEqual(
      expect.arrayContaining(["inst-hb-1", "inst-hb-2"]),
    );

    // 通用 /series 接口对 HEARTBEAT 请求 mom=DAY 也不返回环比
    const genericMomRes = await request.get(
      `/api/reports/series?service=${encodeURIComponent(svc)}&kind=HEARTBEAT&type=jvm&name=heap-used&stat=HITS&range=RECENT_1H&mom=DAY`,
    );
    expect([200, 400]).toContain(genericMomRes.status());
    if (genericMomRes.status() === 200) {
      const genericSeries = (await genericMomRes.json()) as { mom: unknown };
      expect(genericSeries.mom).toBeNull();
    }
  });

  test("Metric 目录、标签候选、上报次数口径（非数值求和）及 OR/AND/零匹配/异常边界", async ({
    request,
  }) => {
    await ensureSafeCurrentHourWindow();
    const svc = uniqueService("metric");
    const metricName = "order.created";
    const ts = safeCurrentHourTimestamps(6, 20);

    // 6 次观测（value 之和为 2699，用于验证 /count 按观测次数=6 而非 value 求和）
    // 2×(app, cn) + 3×(web, cn) + 1×(app, us)
    const specs: Array<{ value: number; labels: Record<string, string> }> = [
      { value: 100, labels: { channel: "app", region: "cn" } },
      { value: 100, labels: { channel: "app", region: "cn" } },
      { value: 500, labels: { channel: "web", region: "cn" } },
      { value: 500, labels: { channel: "web", region: "cn" } },
      { value: 500, labels: { channel: "web", region: "cn" } },
      { value: 999, labels: { channel: "app", region: "us" } },
    ];

    const trees = specs.map((spec, idx) =>
      buildTree({
        serviceName: svc,
        instanceId: "inst-m",
        nodes: [
          metricNode({
            metricName,
            value: spec.value,
            labels: spec.labels,
            timestamp: ts[idx],
          }),
        ],
      }),
    );

    const ingestRes = await ingestTrees(request, trees);
    expect(ingestRes.httpStatus).toBe(202);
    expect(ingestRes.body.acceptedTrees).toBe(6);

    // 1. 轮询指标目录出现 order.created
    await waitUntil(
      async () => {
        const res = await request.get(
          `/api/reports/metric/metrics?service=${encodeURIComponent(svc)}&range=RECENT_1H`,
        );
        expect(res.status()).toBe(200);
        return (await res.json()) as MetricNameRow[];
      },
      (rows) => rows.some((r) => r.name === metricName),
      { description: `metric catalog ${metricName} for ${svc}` },
    );

    // 2. 校验标签候选
    const labelsRes = await request.get(
      `/api/reports/metric/labels?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H`,
    );
    expect(labelsRes.status()).toBe(200);
    const labels = (await labelsRes.json()) as MetricLabelRow[];
    const byKey = new Map(labels.map((l) => [l.key, l.values]));
    expect(byKey.get("channel")).toEqual(expect.arrayContaining(["app", "web"]));
    expect(byKey.get("region")).toEqual(expect.arrayContaining(["cn", "us"]));

    // 3. 无筛选总次数 === 6（观测次数，非数值总和 2699）
    const totalCount = await waitUntil(
      async () => {
        const res = await request.get(
          `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H`,
        );
        expect(res.status()).toBe(200);
        return (await res.json()) as MetricCountResponse;
      },
      (data) => sumCounts(data.points) === 6,
      { description: `metric count total=6 for ${svc}` },
    );
    expect(sumCounts(totalCount.points)).toBe(6);

    // 4. 同键多值 OR：channel in [app, web] => 6
    const orFilter = encodeURIComponent(JSON.stringify({ channel: ["app", "web"] }));
    const orRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=${orFilter}`,
    );
    expect(orRes.status()).toBe(200);
    expect(sumCounts(((await orRes.json()) as MetricCountResponse).points)).toBe(6);

    // 5. 单键筛选：channel=app => 3
    const singleFilter = encodeURIComponent(JSON.stringify({ channel: ["app"] }));
    const singleRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=${singleFilter}`,
    );
    expect(singleRes.status()).toBe(200);
    expect(sumCounts(((await singleRes.json()) as MetricCountResponse).points)).toBe(3);

    // 6. 不同键 AND：channel=app AND region=cn => 2
    const andFilter = encodeURIComponent(JSON.stringify({ channel: ["app"], region: ["cn"] }));
    const andRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=${andFilter}`,
    );
    expect(andRes.status()).toBe(200);
    expect(sumCounts(((await andRes.json()) as MetricCountResponse).points)).toBe(2);

    // 7. 确认无匹配：channel=miniapp => 总计 0（含 ZERO 质量点）
    const zeroFilter = encodeURIComponent(JSON.stringify({ channel: ["miniapp"] }));
    const zeroRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=${zeroFilter}`,
    );
    expect(zeroRes.status()).toBe(200);
    const zeroData = (await zeroRes.json()) as MetricCountResponse;
    expect(sumCounts(zeroData.points)).toBe(0);
    expect(zeroData.points.some((p) => p.quality === "ZERO" && p.value === 0)).toBe(true);

    // 8. 非法 filters JSON → 400
    const badFilterRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=%7Bbroken`,
    );
    expect(badFilterRes.status()).toBe(400);

    // 9. 不存在的指标名 → 404
    const missingMetricRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=nonexistent.metric.xyz&range=RECENT_1H`,
    );
    expect(missingMetricRes.status()).toBe(404);
  });
});
