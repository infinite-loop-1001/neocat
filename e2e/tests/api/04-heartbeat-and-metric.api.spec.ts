import { expect, test } from "@playwright/test";
import { ingestTrees } from "../../helpers/ingest-client.js";
import { stepCheck } from "../../helpers/step-evidence.js";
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
    await stepCheck("Host 指标编目返回 20 项，包含堆、GC 和线程", async () => {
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
    });

    await stepCheck("非法指标名返回 400", async () => {
      const invalidRes = await request.get(
        "/api/reports/heartbeat/instances?service=e2e-nonexistent&metric=invalid-jvm-key&range=RECENT_1H",
      );
      expect(invalidRes.status()).toBe(400);
    });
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

    await stepCheck("三次心跳上报都被接受", async () => {
      const ingestRes = await ingestTrees(request, trees);
      expect(ingestRes.httpStatus).toBe(202);
      expect(ingestRes.body.acceptedTrees).toBe(3);
    });

    await stepCheck("heap-used 取同分钟最后值，两个实例互不合并", async () => {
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
    });

    await stepCheck("没上报的 full-gc-count 保持 null，另一个实例是 2", async () => {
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
    });

    await stepCheck("趋势按实例分开，且不返回环比", async () => {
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

    await stepCheck("6 次 Metric 观测都被接受", async () => {
      const ingestRes = await ingestTrees(request, trees);
      expect(ingestRes.httpStatus).toBe(202);
      expect(ingestRes.body.acceptedTrees).toBe(6);
    });

    await stepCheck("目录里出现 order.created", async () => {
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
    });

    await stepCheck("标签候选包含 channel 与 region", async () => {
    const labelsRes = await request.get(
      `/api/reports/metric/labels?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H`,
    );
    expect(labelsRes.status()).toBe(200);
    const labels = (await labelsRes.json()) as MetricLabelRow[];
    const byKey = new Map(labels.map((l) => [l.key, l.values]));
    expect(byKey.get("channel")).toEqual(expect.arrayContaining(["app", "web"]));
    expect(byKey.get("region")).toEqual(expect.arrayContaining(["cn", "us"]));
    });

    await stepCheck("无筛选时按上报次数计为 6，而不是数值之和", async () => {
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
    });

    await stepCheck("同键多值 OR：channel 为 app 或 web 时次数是 6", async () => {
    const orFilter = encodeURIComponent(JSON.stringify({ channel: ["app", "web"] }));
    const orRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=${orFilter}`,
    );
    expect(orRes.status()).toBe(200);
    expect(sumCounts(((await orRes.json()) as MetricCountResponse).points)).toBe(6);
    });

    await stepCheck("channel=app 的次数是 3", async () => {
    const singleFilter = encodeURIComponent(JSON.stringify({ channel: ["app"] }));
    const singleRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=${singleFilter}`,
    );
    expect(singleRes.status()).toBe(200);
    expect(sumCounts(((await singleRes.json()) as MetricCountResponse).points)).toBe(3);
    });

    await stepCheck("channel=app 且 region=cn 的次数是 2", async () => {
    const andFilter = encodeURIComponent(JSON.stringify({ channel: ["app"], region: ["cn"] }));
    const andRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=${andFilter}`,
    );
    expect(andRes.status()).toBe(200);
    expect(sumCounts(((await andRes.json()) as MetricCountResponse).points)).toBe(2);
    });

    await stepCheck("channel=miniapp 次数为 0，且该分钟是可比较的 0", async () => {
    const zeroFilter = encodeURIComponent(JSON.stringify({ channel: ["miniapp"] }));
    const zeroRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=${zeroFilter}`,
    );
    expect(zeroRes.status()).toBe(200);
    const zeroData = (await zeroRes.json()) as MetricCountResponse;
    expect(sumCounts(zeroData.points)).toBe(0);
    // 已结束的分钟是 ZERO；样本落在仍在写入的当前分钟时是 REALTIME 或 PARTIAL。两者的值都是 0，不是缺口。
    expect(
      zeroData.points.some(
        (point) =>
          point.value === 0 &&
          (point.quality === "ZERO" || point.quality === "REALTIME" || point.quality === "PARTIAL"),
      ),
    ).toBe(true);
    });

    await stepCheck("非法 filters JSON 返回 400", async () => {
    const badFilterRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H&filters=%7Bbroken`,
    );
    expect(badFilterRes.status()).toBe(400);
    });

    await stepCheck("不存在的指标名返回 404", async () => {
    const missingMetricRes = await request.get(
      `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=nonexistent.metric.xyz&range=RECENT_1H`,
    );
    expect(missingMetricRes.status()).toBe(404);
    });
  });
});
