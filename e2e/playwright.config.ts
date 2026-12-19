import fs from "node:fs";
import path from "node:path";
import { defineConfig, devices } from "@playwright/test";
import dotenv from "dotenv";

const envPath = path.join(__dirname, ".env");
if (fs.existsSync(envPath)) {
  dotenv.config({ path: envPath });
}

const API_BASE_URL = process.env.NEOCAT_API_BASE_URL || "http://127.0.0.1:8080";
const UI_BASE_URL = process.env.NEOCAT_UI_BASE_URL || "http://127.0.0.1:5173";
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
  workers: process.env.E2E_WORKERS ? Number(process.env.E2E_WORKERS) : 4,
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
        baseURL: API_BASE_URL,
      },
    },
    {
      name: "api-data",
      testMatch: /api\/(?!.*\.serial\.api\.spec\.ts$).*\.api\.spec\.ts/,
      dependencies: ["setup"],
      fullyParallel: true,
      use: {
        baseURL: API_BASE_URL,
        storageState: SUPER_AUTH_FILE,
      },
    },
    {
      name: "api-serial",
      testMatch: /api\/.*\.serial\.api\.spec\.ts/,
      dependencies: ["setup"],
      fullyParallel: false,
      use: {
        baseURL: API_BASE_URL,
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
        baseURL: UI_BASE_URL,
        storageState: SUPER_AUTH_FILE,
        headless: true,
        trace: "on-first-retry",
        screenshot: "only-on-failure",
        video: "off",
      },
    },
  ],
});
