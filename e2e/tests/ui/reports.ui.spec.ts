import { expect, test, type APIRequestContext, type Locator, type Page } from "@playwright/test";
import { ingestTrees } from "../../helpers/ingest-client.js";
import { attachPageHealthGuards } from "../../helpers/page-health.js";
import { waitUntil } from "../../helpers/poll.js";
import {
  buildTree,
  eventNode,
  metricNode,
  heartbeatNode,
  randomNodeId,
  randomTraceId,
  txNode,
  uniqueService,
} from "../../helpers/proto.js";
import { stepRecord, stepShot } from "../../helpers/step-evidence.js";
import { ensureSafeCurrentHourWindow, safeCurrentHourTimestamps } from "../../helpers/time.js";
import { e2eConfig } from "../../helpers/e2e-config.js";
import { SUPER_AUTH_FILE } from "../../playwright.config.js";

const API_BASE_URL = e2eConfig.apiBaseUrl;

test.describe.configure({ timeout: 60_000 });

test.describe("报表域指标（Event / Problem / Host / Metric / Dependency）", () => {
  let apiRequest: APIRequestContext;

  test.beforeAll(async ({ playwright }) => {
    apiRequest = await playwright.request.newContext({
      baseURL: API_BASE_URL,
      storageState: SUPER_AUTH_FILE,
    });
  });

  test.afterAll(async () => {
    await apiRequest.dispose();
  });

  test("Event：次数与失败率，下钻 Name 与趋势，不展示耗时分位", async ({ page }) => {
    const health = attachPageHealthGuards(page);
    const seeded = await stepRecord("上报 5 条 business/order.paid，其中 1 条失败，并等待 Type 聚合", async () => {
      await ensureSafeCurrentHourWindow();
      const svc = uniqueService("ui-event");
      const ts = safeCurrentHourTimestamps(5, 20);
      const ingestRes = await ingestTrees(
        apiRequest,
        ts.map((timestamp, index) =>
          buildTree({
            serviceName: svc,
            instanceId: "ui-event-1",
            nodes: [
              eventNode({
                category: "business",
                name: "order.paid",
                timestamp,
                status: index === 0 ? "ERROR" : "0",
                exception:
                  index === 0
                    ? { exceptionName: "PaymentDeclinedException", exceptionMessage: "insufficient balance" }
                    : undefined,
              }),
            ],
          }),
        ),
      );
      expect(ingestRes.httpStatus).toBe(202);
      const types = await waitUntil(
        async () => {
          const res = await apiRequest.get(
            `/api/reports/event/types?service=${encodeURIComponent(svc)}&range=RECENT_1H`,
          );
          expect(res.status()).toBe(200);
          return (await res.json()) as Array<{ type: string; total: number; failures: number }>;
        },
        (rows) => rows.some((row) => row.type === "business" && row.total === 5 && row.failures === 1),
        { description: `event types for ${svc}` },
      );
      return { svc, acceptedTrees: ingestRes.body.acceptedTrees, types };
    });

    await stepShot(page, "打开 Event Type 页，Total=5、Fail=1，且没有耗时列", async () => {
      await page.goto(`/svc/${encodeURIComponent(seeded.svc)}/event`);
      await expect(page.getByRole("heading", { name: "Event · Type" })).toBeVisible();
      await expect(kpi(page, "汇总指标", "Total")).toHaveText("5");
      await expect(kpi(page, "汇总指标", "Fail / Fail%")).toHaveText("1 · 20.00%");
      const typeRow = page.getByRole("link", { name: "查看 business" });
      await expect(typeRow.locator("td").nth(1)).toHaveText("5");
      await expect(typeRow.locator("td").nth(2)).toHaveText("1");
      await expect(typeRow.locator("td").nth(3)).toHaveText("20.00%");
      await expect(page.getByRole("columnheader", { name: "TP99" })).toHaveCount(0);
      await expect(page.getByText("Event 仅提供次数类指标与 QPS")).toBeVisible();
      const rail = page.locator(".side-rail");
      for (const label of ["Transaction", "Event", "Problem", "Host", "Metric", "Dependency"]) {
        await expect(rail.getByRole("link", { name: label, exact: true })).toBeVisible();
      }
      await expect(rail.getByRole("link", { name: "Event", exact: true })).toHaveClass(/is-active/);
    });

    await stepShot(page, "下钻 business 的 Name 列表，order.paid 为 5 次、1 次失败", async () => {
      await page.getByRole("link", { name: "查看 business" }).click();
      await expect(page).toHaveURL(new RegExp(`/svc/${seeded.svc}/event/business`));
      await expect(page.getByRole("heading", { name: "Event · business" })).toBeVisible();
      await expect(kpi(page, "Name 汇总指标", "Total")).toHaveText("5");
      await expect(kpi(page, "Name 汇总指标", "Fail")).toHaveText("1");
      const nameRow = page.getByRole("link", { name: "查看 order.paid 趋势" });
      await expect(nameRow.locator("td").nth(1)).toHaveText("5");
      await expect(nameRow.locator("td").nth(2)).toHaveText("1");
      await expect(page.getByRole("columnheader", { name: "Avg" })).toHaveCount(0);
      await expect(page.getByText("点击 Name 查看 Hits/QPS 趋势")).toBeVisible();
    });

    await stepShot(page, "打开 order.paid 趋势，取样里能看到失败，统计项没有耗时", async () => {
      await page.getByRole("link", { name: "查看 order.paid 趋势" }).click();
      await expect(page.getByRole("heading", { name: "Event", exact: true })).toBeVisible();
      await expect(page.getByRole("heading", { name: "调用取样" })).toBeVisible();
      await expect(page.getByText("失败").first()).toBeVisible();
      await expect(page.locator("#stat")).toContainText("Hits（桶内总次数）");
      await expect(page.locator("#stat")).not.toContainText("Avg Duration");
      await expect(page.getByRole("button", { name: "查看消息树" }).first()).toBeVisible();
    });

    await stepShot(page, "确认 Event 流程没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });

  test("Problem：异常与慢 URL 的次数、名称和下钻趋势", async ({ page }) => {
    const health = attachPageHealthGuards(page);
    const seeded = await stepRecord("读取慢阈值，上报 1 条慢 URL 和 1 条 TimeoutException，并等待分类聚合", async () => {
      await ensureSafeCurrentHourWindow();
      const platformRes = await apiRequest.get("/api/platform");
      expect(platformRes.status()).toBe(200);
      const platform = (await platformRes.json()) as { slow: { url: number } };
      const svc = uniqueService("ui-problem");
      const [slowTs, errorTs] = safeCurrentHourTimestamps(2, 30);
      const slowName = "/e2e/ui-problem";
      const ingestRes = await ingestTrees(apiRequest, [
        buildTree({
          serviceName: svc,
          instanceId: "ui-problem-1",
          nodes: [
            txNode({
              category: "URL",
              name: slowName,
              timestamp: slowTs,
              durationMs: platform.slow.url + 80,
            }),
          ],
        }),
        buildTree({
          serviceName: svc,
          instanceId: "ui-problem-1",
          nodes: [
            eventNode({
              category: "business",
              name: "step.failed",
              timestamp: errorTs,
              status: "ERROR",
              exception: { exceptionName: "TimeoutException", exceptionMessage: "upstream timeout" },
            }),
          ],
        }),
      ]);
      expect(ingestRes.httpStatus).toBe(202);
      await waitUntil(
        async () => {
          const res = await apiRequest.get(
            `/api/reports/problem/categories?service=${encodeURIComponent(svc)}&range=RECENT_1H`,
          );
          expect(res.status()).toBe(200);
          return (await res.json()) as Array<{ category: string; total: number }>;
        },
        (rows) => {
          const byCategory = new Map(rows.map((row) => [row.category, row.total]));
          return byCategory.get("EXCEPTION") === 1 && byCategory.get("SLOW_URL") === 1;
        },
        { description: `problem categories for ${svc}` },
      );
      return { svc, slowName, slowUrlMs: platform.slow.url + 80 };
    });

    await stepShot(page, "打开 Problem，只看有数据的 exception 与 long-url，各 1 次", async () => {
      await page.goto(`/svc/${encodeURIComponent(seeded.svc)}/problem`);
      await expect(page.getByRole("heading", { name: "Problem", exact: true })).toBeVisible();
      await page.getByRole("button", { name: /仅有数据/ }).click();
      const exceptionGroup = problemGroup(page, "exception");
      const slowGroup = problemGroup(page, "long-url");
      await expect(page.locator(".problem-category")).toHaveText(["exception", "long-url"]);
      await expect(exceptionGroup.locator(".problem-meta .num")).toHaveText("1");
      await expect(slowGroup.locator(".problem-meta .num")).toHaveText("1");
      await expect(exceptionGroup.locator(".log-glyph").first()).toBeVisible();
      await expect(slowGroup.locator(".log-glyph").first()).toBeVisible();
      await expect(exceptionGroup.getByRole("link", { name: "查看 TimeoutException 趋势" }).locator("td").nth(1)).toHaveText("1");
      await expect(slowGroup.getByRole("link", { name: `查看 ${seeded.slowName} 趋势` }).locator("td").nth(1)).toHaveText("1");
      await expect(page.locator(".side-rail").getByRole("link", { name: "Problem", exact: true })).toHaveClass(/is-active/);
    });

    await stepShot(page, "下钻慢 URL 趋势，Hits 曲线和耗时统计项都在", async () => {
      await problemGroup(page, "long-url").getByRole("link", { name: `查看 ${seeded.slowName} 趋势` }).locator("td").first().click();
      await expect(page).toHaveURL(new RegExp(`/problem/SLOW_URL/${encodeURIComponent(seeded.slowName)}`));
      await expect(page.getByRole("heading", { name: "Problem", exact: true })).toBeVisible();
      await expect(page.getByRole("figure", { name: "默认显示桶内 Hits 总次数" })).toBeVisible();
      await expect(page.getByRole("heading", { name: "调用取样" })).toBeVisible();
      await expect(page.locator("#stat")).toContainText("Avg Duration");
    });

    await stepShot(page, "回到 Problem 再下钻 TimeoutException，异常趋势没有耗时统计项", async () => {
      await page.getByRole("link", { name: "← 返回 Problem" }).click();
      await expect(page.getByRole("heading", { name: "Problem", exact: true })).toBeVisible();
      await page.getByRole("button", { name: /仅有数据/ }).click();
      await problemGroup(page, "exception").getByRole("link", { name: "查看 TimeoutException 趋势" }).locator("td").first().click();
      await expect(page).toHaveURL(/\/problem\/EXCEPTION\/TimeoutException/);
      await expect(page.getByRole("heading", { name: "调用取样" })).toBeVisible();
      await expect(page.locator("#stat")).not.toContainText("Avg Duration");
    });

    await stepShot(page, "确认 Problem 流程没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });

  test("Host：堆内存与线程按实例展示，旧 heartbeat 地址转到 /host", async ({ page }) => {
    const health = attachPageHealthGuards(page);
    const seeded = await stepRecord("上报 1 个 JVM 实例的 heap-used 与线程数，并等待 Host 序列可读", async () => {
      await ensureSafeCurrentHourWindow();
      const svc = uniqueService("ui-host");
      const [timestamp] = safeCurrentHourTimestamps(1);
      const instance = "ui-host-1";
      const ingestRes = await ingestTrees(apiRequest, [
        buildTree({
          serviceName: svc,
          instanceId: instance,
          nodes: [
            heartbeatNode({
              timestamp,
              heartbeat: {
                heapUsedBytes: 240_000_000,
                gcCount: 4,
                threadCount: 25,
                presenceAware: true,
              },
            }),
          ],
        }),
      ]);
      expect(ingestRes.httpStatus).toBe(202);
      await waitUntil(
        async () => {
          const res = await apiRequest.get(
            `/api/reports/heartbeat/instances?service=${encodeURIComponent(svc)}&metric=heap-used&range=RECENT_1H`,
          );
          expect(res.status()).toBe(200);
          return (await res.json()) as Array<{ instance: string; value: number | null }>;
        },
        (rows) => rows.some((row) => row.instance === instance && Number(row.value) === 240_000_000),
        { description: `host heap-used for ${svc}` },
      );
      return { svc, instance };
    });

    await stepShot(page, "打开 Host，堆已用曲线按 ui-host-1 单独展示", async () => {
      await page.goto(`/svc/${encodeURIComponent(seeded.svc)}/host`);
      await expect(page.getByRole("heading", { name: "Host", exact: true })).toBeVisible();
      await expect(page.getByText(`${seeded.svc} / Host (JVM)`)).toBeVisible();
      await page.locator("#hb-category").selectOption("MEMORY");
      const heap = chart(page, "jvm.memory.heap.used");
      await expect(heap.locator(".mini-chart-empty")).toHaveCount(0);
      await expect(heap.locator("canvas")).toBeVisible();
      await expect(heap.getByRole("button", { name: `隐藏 ${seeded.instance} 曲线` })).toBeVisible();
      await expect(page.locator(".side-rail").getByRole("link", { name: "Host", exact: true })).toHaveClass(/is-active/);
      await page.waitForTimeout(400);
    });

    await stepShot(page, "切到线程信息，jvm.threads.live 仍是同一个实例", async () => {
      await page.locator("#hb-category").selectOption("thread");
      const threads = chart(page, "jvm.threads.live");
      await expect(threads.locator("canvas")).toBeVisible();
      await expect(threads.getByRole("button", { name: `隐藏 ${seeded.instance} 曲线` })).toBeVisible();
      await expect(page.getByRole("heading", { name: "线程信息" })).toBeVisible();
      await page.waitForTimeout(400);
    });

    await stepShot(page, "访问旧的 /heartbeat 地址，停在 Host 页", async () => {
      await page.goto(`/svc/${encodeURIComponent(seeded.svc)}/heartbeat`);
      await expect(page).toHaveURL(new RegExp(`/svc/${seeded.svc}/host$`));
      await expect(page.getByRole("heading", { name: "Host", exact: true })).toBeVisible();
      await expect(chart(page, "jvm.memory.heap.used").locator("canvas")).toBeVisible();
    });

    await stepShot(page, "确认 Host 流程没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });

  test("Metric：总览卡片进入详情，标签筛选显示 channel=app", async ({ page }) => {
    const health = attachPageHealthGuards(page);
    const metricName = "ui.checkout";
    const seeded = await stepRecord("上报 3 次 ui.checkout（channel=app），并等待目录与次数聚合", async () => {
      await ensureSafeCurrentHourWindow();
      const svc = uniqueService("ui-metric");
      const ts = safeCurrentHourTimestamps(3, 20);
      const ingestRes = await ingestTrees(
        apiRequest,
        ts.map((timestamp) =>
          buildTree({
            serviceName: svc,
            instanceId: "ui-metric-1",
            nodes: [
              metricNode({
                metricName,
                value: 100,
                labels: { channel: "app" },
                timestamp,
              }),
            ],
          }),
        ),
      );
      expect(ingestRes.httpStatus).toBe(202);
      await waitUntil(
        async () => {
          const res = await apiRequest.get(
            `/api/reports/metric/count?service=${encodeURIComponent(svc)}&metric=${encodeURIComponent(metricName)}&range=RECENT_1H`,
          );
          expect(res.status()).toBe(200);
          const body = (await res.json()) as { points: Array<{ value: number | null }> };
          return body.points.reduce((sum, point) => sum + (point.value === null ? 0 : Number(point.value)), 0);
        },
        (total) => total === 3,
        { description: `metric count for ${svc}` },
      );
      return { svc };
    });

    await stepShot(page, "打开 Metric 总览，能看到 ui.checkout 卡片", async () => {
      await page.goto(`/svc/${encodeURIComponent(seeded.svc)}/metric`);
      await expect(page.getByRole("heading", { name: "Metric", exact: true })).toBeVisible();
      const card = page.locator(".metric-card", { hasText: metricName });
      await expect(card.getByRole("link", { name: metricName })).toBeVisible();
      await expect(card.locator("canvas")).toBeVisible();
      await expect(page.locator(".side-rail").getByRole("link", { name: "Metric", exact: true })).toHaveClass(/is-active/);
      await page.waitForTimeout(400);
    });

    await stepShot(page, "进入详情并勾选 channel=app，当前曲线改为该标签", async () => {
      await page.locator(".metric-card", { hasText: metricName }).getByRole("link", { name: "查看详情 →" }).click();
      await expect(page).toHaveURL(new RegExp(`/metric/${encodeURIComponent(metricName)}`));
      await expect(page.getByRole("heading", { name: metricName, exact: true })).toBeVisible();
      await expect(page.locator(".metric-selection")).toContainText("总量");
      await page.getByRole("checkbox", { name: "app" }).check();
      await expect(page.locator(".metric-selection")).toContainText("channel=app");
      await expect(page.getByText("count（上报次数）").first()).toBeVisible();
      await expect(page.locator("canvas").first()).toBeVisible();
      await page.waitForTimeout(400);
    });

    await stepShot(page, "确认 Metric 流程没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });

  test("Dependency：下游调用次数与失败率显示在依赖表", async ({ page }) => {
    const health = attachPageHealthGuards(page);
    const seeded = await stepRecord("上报 2 次下游调用，其中 1 次失败，并等待依赖边聚合", async () => {
      await ensureSafeCurrentHourWindow();
      const svc = uniqueService("ui-dep-up");
      const peer = uniqueService("ui-dep-down");
      const ts = safeCurrentHourTimestamps(2, 30);
      const trees = ts.map((timestamp, index) => {
        const traceId = randomTraceId();
        const rootId = randomNodeId();
        const callId = randomNodeId();
        const failed = index === 0;
        return buildTree({
          serviceName: svc,
          instanceId: "ui-dep-1",
          traceId,
          messageId: `${traceId}-${rootId}`,
          nodes: [
            txNode({
              nodeId: rootId,
              category: "URL",
              name: "/e2e/ui-dep",
              timestamp,
              durationMs: 40,
            }),
            txNode({
              nodeId: callId,
              parentNodeId: rootId,
              category: "CALL",
              name: `HTTP ${peer}/charge`,
              timestamp: timestamp + 5,
              durationMs: 20,
              status: failed ? "ERROR" : "0",
              remoteCall: {
                downstreamService: peer,
                callType: "HTTP",
                status: failed ? "ERROR" : "0",
              },
            }),
          ],
        });
      });
      const ingestRes = await ingestTrees(apiRequest, trees);
      expect(ingestRes.httpStatus).toBe(202);
      await waitUntil(
        async () => {
          const res = await apiRequest.get(
            `/api/reports/dependency/downstream?service=${encodeURIComponent(svc)}&range=RECENT_1H`,
          );
          expect(res.status()).toBe(200);
          return (await res.json()) as Array<{ peer: string; calls: number; failureRate: number }>;
        },
        (rows) =>
          rows.some(
            (row) => row.peer === peer && row.calls === 2 && Math.abs(Number(row.failureRate) - 0.5) < 0.001,
          ),
        { description: `dependency ${svc} -> ${peer}` },
      );
      return { svc, peer };
    });

    await stepShot(page, "打开 Dependency，下游 1 个、调用 2 次、失败率 50%", async () => {
      await page.goto(`/svc/${encodeURIComponent(seeded.svc)}/dependency`);
      await expect(page.getByRole("heading", { name: "Dependency", exact: true })).toBeVisible();
      await expect(kpi(page, "依赖汇总", "Downstream Peers")).toHaveText("1");
      await expect(kpi(page, "依赖汇总", "Outbound Calls")).toHaveText("2");
      const row = page.getByRole("link", { name: seeded.peer });
      await expect(row.getByRole("cell").nth(1)).toHaveText("2");
      await expect(row.getByRole("cell").nth(2)).toHaveText("50.00%");
      await expect(page.getByRole("heading", { name: "下游（本服务调用）" })).toBeVisible();
      await expect(page.locator(".side-rail").getByRole("link", { name: "Dependency", exact: true })).toHaveClass(/is-active/);
    });

    await stepShot(page, "确认 Dependency 流程没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });
});

function kpi(page: Page, regionName: string, label: string): Locator {
  return page
    .getByRole("region", { name: regionName })
    .locator(".kpi-cell")
    .filter({ has: page.locator(".kpi-label", { hasText: new RegExp(`^${escapeRegExp(label)}$`) }) })
    .locator(".kpi-value");
}

function problemGroup(page: Page, category: string): Locator {
  return page.locator(".problem-group").filter({
    has: page.locator(".problem-category", { hasText: new RegExp(`^${escapeRegExp(category)}$`) }),
  });
}

function chart(page: Page, title: string): Locator {
  return page.locator("figure.mini-chart").filter({
    has: page.locator(".mini-chart-title", { hasText: title }),
  });
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}
