import fs from "node:fs";
import path from "node:path";
import { expect, test as setup } from "@playwright/test";
import { SUPER_AUTH_FILE } from "../playwright.config.js";

interface InitStatusResponse {
  initialized: boolean;
}

interface LoginResponse {
  user: {
    userAccount: string;
    role: string;
  };
  mustChangePassword: boolean;
}

interface CurrentUserResponse {
  userAccount: string;
  role: string;
  mustChangePassword: boolean;
}

interface StorageStateCookie {
  name: string;
  value: string;
  domain: string;
  path: string;
  expires: number;
  httpOnly: boolean;
  secure: boolean;
  sameSite: "Strict" | "Lax" | "None";
}

interface StorageStateJson {
  cookies: StorageStateCookie[];
  origins: Array<unknown>;
}

const SUPER_USER = process.env.NEOCAT_SUPER_USER || "admin";
const SUPER_PASS = process.env.NEOCAT_SUPER_PASS || "Admin123456!";
const TIMEZONE = process.env.NEOCAT_TIMEZONE || "Asia/Shanghai";
const API_BASE_URL = process.env.NEOCAT_API_BASE_URL || "http://127.0.0.1:8080";
const UI_BASE_URL = process.env.NEOCAT_UI_BASE_URL || "http://127.0.0.1:5173";

setup("authenticate as super admin (idempotent bootstrap)", async ({ request }) => {
  const statusRes = await request.get("/api/platform/init-status");
  expect(statusRes.status(), "GET /api/platform/init-status 应返回 200，请确认后端已启动").toBe(200);
  const initStatus = (await statusRes.json()) as InitStatusResponse;

  if (!initStatus.initialized) {
    const tempPass = `${SUPER_PASS}#init`;
    const initRes = await request.post("/api/platform/initialize", {
      data: {
        timezone: TIMEZONE,
        adminUsername: SUPER_USER,
        adminPassword: tempPass,
      },
    });
    expect(
      [200, 409].includes(initRes.status()),
      `POST /api/platform/initialize 失败: ${initRes.status()} ${await initRes.text()}`,
    ).toBeTruthy();

    if (initRes.status() === 200) {
      const firstLogin = await request.post("/api/login", {
        data: { userAccount: SUPER_USER, password: tempPass },
      });
      expect(firstLogin.status(), "初始超管首次登录应返回 200").toBe(200);
      const firstBody = (await firstLogin.json()) as LoginResponse;
      expect(firstBody.mustChangePassword, "初始超管首登必须要求强制改密").toBe(true);

      const changeRes = await request.post("/api/me/password", {
        data: { oldPassword: tempPass, newPassword: SUPER_PASS },
      });
      expect(changeRes.status(), "初始超管强制改密应返回 200").toBe(200);

      // 校验当前会话是否仍有效，若改密后失效则使用新密码重新登录
      const afterChangeMe = await request.get("/api/me");
      if (afterChangeMe.status() !== 200) {
        const relogin = await request.post("/api/login", {
          data: { userAccount: SUPER_USER, password: SUPER_PASS },
        });
        expect(relogin.status(), "改密后重新登录应返回 200").toBe(200);
      }
    } else {
      // 并发初始化命中 409，直接按已初始化账号登录
      const loginRes = await request.post("/api/login", {
        data: { userAccount: SUPER_USER, password: SUPER_PASS },
      });
      expect(loginRes.status(), "已初始化环境登录失败，请检查 e2e/.env 中超管凭据").toBe(200);
    }
  } else {
    const loginRes = await request.post("/api/login", {
      data: { userAccount: SUPER_USER, password: SUPER_PASS },
    });
    expect(
      loginRes.status(),
      `POST /api/login 失败 (${loginRes.status()})，请核对 e2e/.env 中的 NEOCAT_SUPER_USER / NEOCAT_SUPER_PASS`,
    ).toBe(200);
    const loginBody = (await loginRes.json()) as LoginResponse;
    expect(
      loginBody.mustChangePassword,
      "当前超管账号处于 mustChangePassword=true 状态，请先完成首次改密或清空数据库重新初始化",
    ).toBe(false);
  }

  const meRes = await request.get("/api/me");
  expect(meRes.status(), "GET /api/me 应返回 200").toBe(200);
  const me = (await meRes.json()) as CurrentUserResponse;
  expect(me.userAccount).toBe(SUPER_USER);
  expect(me.role).toBe("SUPER_ADMIN");
  expect(me.mustChangePassword).toBe(false);

  fs.mkdirSync(path.dirname(SUPER_AUTH_FILE), { recursive: true });
  await request.storageState({ path: SUPER_AUTH_FILE });

  // 若 API 与 UI 主机名不同（如 127.0.0.1 vs localhost），补写一份同值 Cookie 供 ui-smoke 复用
  const apiHost = new URL(API_BASE_URL).hostname;
  const uiUrl = new URL(UI_BASE_URL);
  if (apiHost !== uiUrl.hostname) {
    const raw = fs.readFileSync(SUPER_AUTH_FILE, "utf8");
    const state = JSON.parse(raw) as StorageStateJson;
    const sessionCookie = state.cookies.find((c) => c.name === "NC_SESSION");
    if (sessionCookie && !state.cookies.some((c) => c.name === "NC_SESSION" && c.domain === uiUrl.hostname)) {
      state.cookies.push({
        ...sessionCookie,
        domain: uiUrl.hostname,
        secure: uiUrl.protocol === "https:",
      });
      fs.writeFileSync(SUPER_AUTH_FILE, JSON.stringify(state, null, 2), "utf8");
    }
  }
});
