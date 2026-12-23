import { test, type Page } from "@playwright/test";

/**
 * 每个界面步骤先执行断言，再把这一步结束后的整页截图挂到该步骤上。
 * 断言失败时仍然截图，方便在 HTML 报告里直接看到失败画面。
 */
export async function stepShot(page: Page, title: string, action: () => Promise<void>): Promise<void> {
  await test.step(title, async () => {
    let failure: unknown;
    try {
      await action();
    } catch (error) {
      failure = error;
    }

    try {
      const png = await page.screenshot({ fullPage: true, animations: "disabled" });
      await test.info().attach(`${attachmentName(title)}.png`, {
        body: png,
        contentType: "image/png",
      });
    } catch (shotError) {
      if (!failure) {
        throw shotError;
      }
    }

    if (failure) {
      throw failure;
    }
  });
}

/**
 * 没有页面的步骤（造数、接口核对）把这一步的结果挂成 JSON。
 * 报告里仍然能看到步骤名称和该步产出。
 */
/** 接口用例里的一步。没有页面可截，断言通过后把该步名称记入报告。 */
export async function stepCheck(title: string, action: () => Promise<void>): Promise<void> {
  await test.step(title, async () => {
    await action();
    await test.info().attach(`${attachmentName(title)}.json`, {
      body: Buffer.from(JSON.stringify({ step: title, passed: true }), "utf8"),
      contentType: "application/json",
    });
  });
}

export async function stepRecord<T>(title: string, action: () => Promise<T>): Promise<T> {
  return test.step(title, async () => {
    const value = await action();
    const json = JSON.stringify(value ?? null, null, 2) ?? "null";
    await test.info().attach(`${attachmentName(title)}.json`, {
      body: Buffer.from(json, "utf8"),
      contentType: "application/json",
    });
    return value;
  });
}

function attachmentName(title: string): string {
  const cleaned = title.replace(/[\\/:*?"<>|]+/g, " ").replace(/\s+/g, " ").trim();
  return cleaned.slice(0, 120);
}
