import fs from "node:fs";
import path from "node:path";
import dotenv from "dotenv";

export type E2eRunTarget = "local" | "sandbox";

const LOCAL_HOST = "127.0.0.1";
const SANDBOX_HOST = "host.docker.internal";
const DEFAULT_API_PORT = 8080;
const DEFAULT_UI_PORT = 5173;
const DEFAULT_WORKERS = 4;

let dotenvLoaded = false;

/**
 * E2E 运行配置。
 *
 * `NEOCAT_TARGET` 决定服务主机：
 * - `auto`（默认）：`IS_SANDBOX=1`、`/.dockerenv`、`/run/.containerenv` 或 cgroup 显示容器时走 `host.docker.internal`，否则走 `127.0.0.1`
 * - `local`：`127.0.0.1`
 * - `sandbox`：`host.docker.internal`
 *
 * 端口默认 API 8080、UI 5173，可用 `NEOCAT_API_PORT` / `NEOCAT_UI_PORT` 覆盖。
 * 显式设置 `NEOCAT_API_BASE_URL` / `NEOCAT_UI_BASE_URL` 时使用该完整地址。
 */
export class E2eConfig {
  readonly target: E2eRunTarget;
  readonly apiBaseUrl: string;
  readonly uiBaseUrl: string;
  readonly superUser: string;
  readonly superPass: string;
  readonly timezone: string;
  readonly ingestToken: string | undefined;
  readonly workers: number;

  private constructor(values: {
    target: E2eRunTarget;
    apiBaseUrl: string;
    uiBaseUrl: string;
    superUser: string;
    superPass: string;
    timezone: string;
    ingestToken: string | undefined;
    workers: number;
  }) {
    this.target = values.target;
    this.apiBaseUrl = values.apiBaseUrl;
    this.uiBaseUrl = values.uiBaseUrl;
    this.superUser = values.superUser;
    this.superPass = values.superPass;
    this.timezone = values.timezone;
    this.ingestToken = values.ingestToken;
    this.workers = values.workers;
  }

  static load(env: NodeJS.ProcessEnv = process.env): E2eConfig {
    loadDotenv();
    const target = resolveTarget(env);
    const ingestToken = env.NEOCAT_INGEST_TOKEN?.trim();
    return new E2eConfig({
      target,
      apiBaseUrl: resolveBaseUrl(env.NEOCAT_API_BASE_URL, env.NEOCAT_API_PORT, DEFAULT_API_PORT, target),
      uiBaseUrl: resolveBaseUrl(env.NEOCAT_UI_BASE_URL, env.NEOCAT_UI_PORT, DEFAULT_UI_PORT, target),
      superUser: env.NEOCAT_SUPER_USER?.trim() || "admin",
      superPass: env.NEOCAT_SUPER_PASS || "Admin123456!",
      timezone: env.NEOCAT_TIMEZONE?.trim() || "Asia/Shanghai",
      ingestToken: ingestToken ? ingestToken : undefined,
      workers: resolveWorkers(env.E2E_WORKERS),
    });
  }
}

export const e2eConfig = E2eConfig.load();

function loadDotenv(): void {
  if (dotenvLoaded) {
    return;
  }
  dotenvLoaded = true;
  const envPath = path.join(e2eDirectory(), ".env");
  if (fs.existsSync(envPath)) {
    dotenv.config({ path: envPath });
  }
}

function e2eDirectory(): string {
  const besideHelper = path.resolve(__dirname, "..");
  if (fs.existsSync(path.join(besideHelper, "playwright.config.ts"))) {
    return besideHelper;
  }
  if (fs.existsSync(path.join(process.cwd(), "playwright.config.ts"))) {
    return process.cwd();
  }
  const nested = path.resolve(process.cwd(), "e2e");
  if (fs.existsSync(path.join(nested, "playwright.config.ts"))) {
    return nested;
  }
  return besideHelper;
}

function resolveTarget(env: NodeJS.ProcessEnv): E2eRunTarget {
  const raw = env.NEOCAT_TARGET?.trim().toLowerCase();
  if (raw === undefined || raw === "" || raw === "auto") {
    return isContainer(env) ? "sandbox" : "local";
  }
  if (raw === "local" || raw === "sandbox") {
    return raw;
  }
  throw new Error(`NEOCAT_TARGET 只能是 auto、local 或 sandbox，当前为 ${env.NEOCAT_TARGET}`);
}

function isContainer(env: NodeJS.ProcessEnv): boolean {
  if (env.IS_SANDBOX === "1") {
    return true;
  }
  if (fs.existsSync("/.dockerenv") || fs.existsSync("/run/.containerenv")) {
    return true;
  }
  return cgroupLooksLikeContainer();
}

function cgroupLooksLikeContainer(): boolean {
  try {
    const text = fs.readFileSync("/proc/1/cgroup", "utf8");
    return text.includes("/docker/") || text.includes("/kubepods/");
  } catch {
    return false;
  }
}

function resolveBaseUrl(
  explicit: string | undefined,
  portRaw: string | undefined,
  defaultPort: number,
  target: E2eRunTarget,
): string {
  const trimmed = explicit?.trim();
  if (trimmed) {
    return stripTrailingSlash(trimmed);
  }
  const host = target === "sandbox" ? SANDBOX_HOST : LOCAL_HOST;
  return `http://${host}:${resolvePort(portRaw, defaultPort)}`;
}

function resolvePort(raw: string | undefined, fallback: number): number {
  const trimmed = raw?.trim();
  if (trimmed === undefined || trimmed === "") {
    return fallback;
  }
  if (!/^\d+$/.test(trimmed)) {
    throw new Error(`端口必须是数字，当前为 ${raw}`);
  }
  return Number(trimmed);
}

function resolveWorkers(raw: string | undefined): number {
  const trimmed = raw?.trim();
  if (trimmed === undefined || trimmed === "") {
    return DEFAULT_WORKERS;
  }
  if (!/^\d+$/.test(trimmed) || Number(trimmed) < 1) {
    throw new Error(`E2E_WORKERS 必须是正整数，当前为 ${raw}`);
  }
  return Number(trimmed);
}

function stripTrailingSlash(url: string): string {
  return url.endsWith("/") ? url.slice(0, -1) : url;
}
