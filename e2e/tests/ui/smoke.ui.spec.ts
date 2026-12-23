import { expect, test, type APIRequestContext } from "@playwright/test";
import { ingestTrees } from "../../helpers/ingest-client.js";
import { attachPageHealthGuards } from "../../helpers/page-health.js";
import { waitUntil } from "../../helpers/poll.js";
import {
  buildTree,
  messageIdOf,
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

test.describe("UI Smoke (Headless Chromium)", () => {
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

  test("1. /services Services 标题正常渲染且无未捕获异常或 5xx", async ({ page }) => {
    const health = attachPageHealthGuards(page);

    await stepShot(page, "打开服务目录，Services 标题和表格可见", async () => {
      await page.goto("/services");
      await expect(page.getByRole("heading", { name: "Services" })).toBeVisible();
      await expect(page.locator("table.data-table")).toBeVisible();
    });

    await stepShot(page, "确认服务目录没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });

  test("2. /admin/platform 慢阈值与 4 通知通道渲染正常且敏感字段不回显明文", async ({ page }) => {
    const health = attachPageHealthGuards(page);

    await stepShot(page, "打开平台配置页", async () => {
      await page.goto("/admin/platform");
      await expect(page.getByRole("heading", { name: "平台配置" })).toBeVisible();
    });

    await stepShot(page, "四个慢阈值输入框已加载且不为空", async () => {
      for (const id of ["#slowUrl", "#slowSql", "#slowCall", "#slowCache"]) {
        const input = page.locator(id);
        await expect(input).toBeVisible();
        await expect(input).not.toHaveValue("");
      }
    });

    await stepShot(page, "四个通知通道卡片都在页面上", async () => {
      await expect(page.getByText("飞书（群机器人）")).toBeVisible();
      await expect(page.getByText("钉钉（群机器人）")).toBeVisible();
      await expect(page.getByText("Telegram（Bot）")).toBeVisible();
      await expect(page.getByText("邮件（SMTP）")).toBeVisible();
    });

    await stepShot(page, "密钥输入框是 password 且不回显明文", async () => {
      for (const secretId of [
        "#feishuWebhook",
        "#feishuSecret",
        "#dingtalkWebhook",
        "#dingtalkSecret",
        "#tgToken",
        "#smtpPass",
      ]) {
        const secretInput = page.locator(secretId);
        await expect(secretInput).toHaveAttribute("type", "password");
        await expect(secretInput).toHaveValue("");
      }
    });

    await stepShot(page, "确认平台配置页没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });

  test("3. API 造数后访问 /svc/<svc>/transaction 并下钻至 Name 与 Series", async ({ page }) => {
    const health = attachPageHealthGuards(page);
    const seeded = await stepRecord("上报 3 条 URL Transaction，并等待 Type 聚合为 3", async () => {
      await ensureSafeCurrentHourWindow();
      const svc = uniqueService("ui-tx");
      const txName = "/e2e/ui-smoke";
      const ts = safeCurrentHourTimestamps(3, 50);
      const ingestRes = await ingestTrees(
        apiRequest,
        ts.map((t, idx) =>
          buildTree({
            serviceName: svc,
            instanceId: "ui-inst-1",
            nodes: [txNode({ category: "URL", name: txName, timestamp: t, durationMs: 30 + idx * 10 })],
          }),
        ),
      );
      expect(ingestRes.httpStatus).toBe(202);
      await waitUntil(
        async () => {
          const res = await apiRequest.get(
            `/api/reports/transaction/types?service=${encodeURIComponent(svc)}&range=RECENT_1H`,
          );
          return (await res.json()) as Array<{ type: string; total: number }>;
        },
        (rows) => rows.some((r) => r.type === "URL" && r.total === 3),
        { description: `UI smoke seed ${svc}` },
      );
      return { svc, txName, acceptedTrees: ingestRes.body.acceptedTrees };
    });

    await stepShot(page, "打开 Transaction Type 页，能看到 URL", async () => {
      await page.goto(`/svc/${encodeURIComponent(seeded.svc)}/transaction`);
      await expect(page.getByRole("heading", { name: "Transaction · Type" })).toBeVisible();
      await expect(page.getByRole("link", { name: "查看 URL" })).toBeVisible();
    });

    await stepShot(page, "下钻到 URL 的 Name 列表", async () => {
      await page.getByRole("link", { name: "查看 URL" }).click();
      await expect(page).toHaveURL(new RegExp(`/svc/${seeded.svc}/transaction/URL`));
      await expect(page.getByRole("heading", { name: "Transaction · URL" })).toBeVisible();
      await expect(page.getByRole("link", { name: `查看 ${seeded.txName} 趋势` })).toBeVisible();
    });

    await stepShot(page, "下钻到调用取样，消息树入口可见", async () => {
      await page.getByRole("link", { name: `查看 ${seeded.txName} 趋势` }).click();
      await expect(page.getByRole("heading", { name: "调用取样" })).toBeVisible();
      await expect(page.getByRole("button", { name: "查看消息树" }).first()).toBeVisible();
    });

    await stepShot(page, "确认 Transaction 下钻没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });

  test("4. API 造数双树验证 /message-trees 上游跳转与 /trace 跨服务树渲染", async ({ page }) => {
    const health = attachPageHealthGuards(page);
    const seeded = await stepRecord("上报上下游两棵 MessageTree，并等待单树与 Trace 可查询", async () => {
      await ensureSafeCurrentHourWindow();
      const svcUp = uniqueService("ui-up");
      const svcDown = uniqueService("ui-down");
      const [ts] = safeCurrentHourTimestamps(1);
      const traceId = randomTraceId();
      const upRootId = randomNodeId();
      const callNodeId = randomNodeId();
      const downRootId = randomNodeId();
      const upMsgId = messageIdOf(traceId, upRootId);
      const downMsgId = messageIdOf(traceId, downRootId);

      const ingestRes = await ingestTrees(apiRequest, [
        buildTree({
          serviceName: svcUp,
          instanceId: "up-ui-1",
          traceId,
          messageId: upMsgId,
          nodes: [
            txNode({ nodeId: upRootId, category: "URL", name: "/ui/entry", timestamp: ts, durationMs: 90 }),
            txNode({
              nodeId: callNodeId,
              parentNodeId: upRootId,
              category: "CALL",
              name: "HTTP /ui/downstream",
              timestamp: ts + 10,
              durationMs: 60,
              remoteCall: { downstreamService: svcDown, callType: "HTTP", status: "0" },
            }),
          ],
        }),
        buildTree({
          serviceName: svcDown,
          instanceId: "down-ui-1",
          traceId,
          messageId: downMsgId,
          parentMessageId: upMsgId,
          callerNodeId: callNodeId,
          nodes: [
            txNode({ nodeId: downRootId, category: "URL", name: "/ui/downstream", timestamp: ts + 15, durationMs: 45 }),
          ],
        }),
      ]);
      expect(ingestRes.httpStatus).toBe(202);

      await waitUntil(
        async () => {
          const [mtRes, trRes] = await Promise.all([
            apiRequest.get(`/api/message-trees/${encodeURIComponent(downMsgId)}`),
            apiRequest.get(`/api/traces/${encodeURIComponent(traceId)}`),
          ]);
          return mtRes.status() === 200 && trRes.status() === 200;
        },
        (ready) => ready,
        { description: `UI smoke message-tree & trace ${traceId}` },
      );
      return { svcUp, svcDown, traceId, upMsgId, downMsgId };
    });

    await stepShot(page, "打开下游 MessageTree，上游链接可见", async () => {
      await page.goto(`/message-trees/${encodeURIComponent(seeded.downMsgId)}`);
      await expect(page.getByRole("heading", { name: "MessageTree" })).toBeVisible();
      await expect(page.getByText(seeded.svcDown).first()).toBeVisible();
      await expect(page.getByRole("link", { name: "← 上游 MessageTree" })).toBeVisible();
    });

    await stepShot(page, "跳到上游 MessageTree", async () => {
      await page.getByRole("link", { name: "← 上游 MessageTree" }).click();
      await expect(page).toHaveURL(new RegExp(`/message-trees/${seeded.upMsgId}`));
      await expect(page.getByText(seeded.svcUp).first()).toBeVisible();
      await expect(page.getByRole("link", { name: "查看完整跨服务 Trace →" })).toBeVisible();
    });

    await stepShot(page, "打开跨服务 Trace，两棵树都在", async () => {
      await page.getByRole("link", { name: "查看完整跨服务 Trace →" }).click();
      await expect(page).toHaveURL(new RegExp(`/trace/${seeded.traceId}`));
      await expect(page.getByRole("heading", { name: "Trace 查询" })).toBeVisible();
      await expect(page.getByText("2 服务 · 2 棵树")).toBeVisible();
      await expect(page.getByText(seeded.svcUp).first()).toBeVisible();
      await expect(page.getByText(seeded.svcDown).first()).toBeVisible();
    });

    await stepShot(page, "确认消息树与 Trace 没有未捕获异常或 5xx", async () => {
      health.assertHealthy();
    });
  });
});
