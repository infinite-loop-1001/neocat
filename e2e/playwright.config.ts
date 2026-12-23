import path from "node:path";
import { defineConfig, devices } from "@playwright/test";
import { e2eConfig } from "./helpers/e2e-config.js";

export const SUPER_AUTH_FILE = path.join(__dirname, ".auth/super.json");

export default defineConfig({
  testDir: "./tests",
  timeout: 45_000,
  expect: {
    timeout: 10_000,
  },
  fullyParallel: true,
  forbidOnly: Boolean(process.env.CI),
  retries: 0,
  workers: e2eConfig.workers,
  reporter: [
    ["list"],
    ["html", { open: "never", outputFolder: "playwright-report" }],
  ],
  outputDir: "test-results",
  use: {
    extraHTTPHeaders: {
      Accept: "application/json",
    },
  },
  projects: [
    {
      name: "setup",
      testMatch: /.*\.setup\.ts/,
      use: {
        baseURL: e2eConfig.apiBaseUrl,
      },
    },
    {
      name: "api-data",
      testMatch: /api\/(?!.*\.serial\.api\.spec\.ts$).*\.api\.spec\.ts/,
      dependencies: ["setup"],
      fullyParallel: true,
      use: {
        baseURL: e2eConfig.apiBaseUrl,
        storageState: SUPER_AUTH_FILE,
      },
    },
    {
      name: "api-serial",
      testMatch: /api\/.*\.serial\.api\.spec\.ts/,
      dependencies: ["setup"],
      fullyParallel: false,
      use: {
        baseURL: e2eConfig.apiBaseUrl,
        storageState: SUPER_AUTH_FILE,
      },
    },
    {
      name: "ui-smoke",
      testMatch: /ui\/.*\.ui\.spec\.ts/,
      dependencies: ["setup"],
      fullyParallel: false,
      use: {
        ...devices["Desktop Chrome"],
        baseURL: e2eConfig.uiBaseUrl,
        storageState: SUPER_AUTH_FILE,
        headless: true,
        trace: "on-first-retry",
        screenshot: "only-on-failure",
        video: "off",
      },
    },
  ],
});
