import { expect, test, type APIRequestContext, type Page } from "@playwright/test";
import { ingestTrees } from "../../helpers/ingest-client.js";
import { waitUntil } from "../../helpers/poll.js";
import {
  buildTree,
  messageIdOf,
  randomNodeId,
  randomTraceId,
  txNode,
  uniqueService,
} from "../../helpers/proto.js";
import { ensureSafeCurrentHourWindow, safeCurrentHourTimestamps } from "../../helpers/time.js";
import { SUPER_AUTH_FILE } from "../../playwright.config.js";

const API_BASE_URL = process.env.NEOCAT_API_BASE_URL || "http://127.0.0.1:8080";

interface PageHealthTracker {
  assertHealthy: () => void;
}

function attachPageHealthGuards(page: Page): PageHealthTracker {
  const pageErrors: string[] = [];
  const serverErrors: string[] = [];

  page.on("pageerror", (err) => {
    pageErrors.push(err.message);
  });
  page.on("response", (res) => {
    if (res.status() >= 500) {
      serverErrors.push(`${res.status()} ${res.url()}`);
    }
  });

  return {
    assertHealthy() {
      expect(pageErrors, `页面出现未捕获 JS 异常: ${pageErrors.join("; ")}`).toEqual([]);
      expect(serverErrors, `页面触发 >= 500 服务端错误: ${serverErrors.join("; ")}`).toEqual([]);
    },
  };
}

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

  test("1. /services 服务列表正常渲染且无未捕获异常或 5xx", async ({ page }) => {
    const health = attachPageHealthGuards(page);

    await page.goto("/services");
    await expect(page.getByRole("heading", { name: "服务列表" })).toBeVisible();
    await expect(page.locator("table.data-table")).toBeVisible();

    health.assertHealthy();
  });

  test("2. /admin/platform 慢阈值与 4 通知通道渲染正常且敏感字段不回显明文", async ({ page }) => {
    const health = attachPageHealthGuards(page);

    await page.goto("/admin/platform");
    await expect(page.getByRole("heading", { name: "平台配置" })).toBeVisible();

    // 慢阈值四个输入框正常加载
    for (const id of ["#slowUrl", "#slowSql", "#slowCall", "#slowCache"]) {
      const input = page.locator(id);
      await expect(input).toBeVisible();
      await expect(input).not.toHaveValue("");
    }

    // 四个平台级通知通道卡片全部渲染
    await expect(page.getByText("飞书（群机器人）")).toBeVisible();
    await expect(page.getByText("钉钉（群机器人）")).toBeVisible();
    await expect(page.getByText("Telegram（Bot）")).toBeVisible();
    await expect(page.getByText("邮件（SMTP）")).toBeVisible();

    // 密钥类输入框保持 password 类型且不回显明文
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

    health.assertHealthy();
  });

  test("3. API 造数后访问 /svc/<svc>/transaction 并下钻至 Name 与 Series", async ({ page }) => {
    const health = attachPageHealthGuards(page);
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

    // 等待后端聚合完成后再打开页面，避免前端首屏撞上异步延迟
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

    // Type 层
    await page.goto(`/svc/${encodeURIComponent(svc)}/transaction`);
    await expect(page.getByRole("heading", { name: "Transaction · Type" })).toBeVisible();
    const urlRow = page.getByRole("link", { name: "查看 URL" });
    await expect(urlRow).toBeVisible();

    // 下钻到 Name 层
    await urlRow.click();
    await expect(page).toHaveURL(new RegExp(`/svc/${svc}/transaction/URL`));
    await expect(page.getByRole("heading", { name: "Transaction · URL · Name" })).toBeVisible();
    const nameRow = page.getByRole("link", { name: `查看 ${txName} 趋势` });
    await expect(nameRow).toBeVisible();

    // 下钻到 Series 层并验证取样表加载
    await nameRow.click();
    await expect(page.getByRole("heading", { name: "调用取样" })).toBeVisible();
    await expect(page.getByRole("button", { name: "查看消息树" }).first()).toBeVisible();

    health.assertHealthy();
  });

  test("4. API 造数双树验证 /message-trees 上游跳转与 /trace 跨服务树渲染", async ({ page }) => {
    const health = attachPageHealthGuards(page);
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
        rootMessageId: upMsgId,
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
        rootMessageId: upMsgId,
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

    // 打开下游单服务 MessageTree，校验「← 上游 MessageTree」跳转
    await page.goto(`/message-trees/${encodeURIComponent(downMsgId)}`);
    await expect(page.getByRole("heading", { name: "MessageTree" })).toBeVisible();
    await expect(page.getByText(svcDown).first()).toBeVisible();

    const parentLink = page.getByRole("link", { name: "← 上游 MessageTree" });
    await expect(parentLink).toBeVisible();
    await parentLink.click();

    await expect(page).toHaveURL(new RegExp(`/message-trees/${upMsgId}`));
    await expect(page.getByText(svcUp).first()).toBeVisible();

    // 点击「查看完整跨服务 Trace →」跳转跨服务 Trace 视图
    const fullTraceLink = page.getByRole("link", { name: "查看完整跨服务 Trace →" });
    await expect(fullTraceLink).toBeVisible();
    await fullTraceLink.click();

    await expect(page).toHaveURL(new RegExp(`/trace/${traceId}`));
    await expect(page.getByRole("heading", { name: "Trace 查询" })).toBeVisible();
    await expect(page.getByText("2 服务 · 2 棵树")).toBeVisible();
    await expect(page.getByText(svcUp).first()).toBeVisible();
    await expect(page.getByText(svcDown).first()).toBeVisible();

    health.assertHealthy();
  });
});
