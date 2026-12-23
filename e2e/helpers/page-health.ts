import { expect, type Page } from "@playwright/test";

export interface PageHealthTracker {
  assertHealthy: () => void;
}

export function attachPageHealthGuards(page: Page): PageHealthTracker {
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
