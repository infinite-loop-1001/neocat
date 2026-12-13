/**
 * Mock 路由（技术方案 03-api-contract.md §9）。
 *
 * 覆盖接口全集，且**报表数据包含 null 缺口与部分覆盖桶**，
 * 以便在 mock 开关打开的状态下验证「缺数≠0」这条 PRD 口径是否被前端正确处理。
 *
 * 状态在模块内可变，因此 mock 模式下可以真实地走完
 * 「登录 → 报表 → 大盘 → 告警」全流程（含创建、启停、删除）。
 */

import { ApiError } from "../api/error";
import { ERROR_CODE as E } from "../api/error-codes";
import * as d from "./dataset";
import { metricCount, metricLabels, metricsForService } from "./metric-dataset";
import { decodeFilters } from "../api/metric-filters";
import { readSession, writeSession } from "./session";
import type {
  Account,
  AlertRule,
  Card,
  ChannelConfigsResponse,
  Dashboard,
  MockOrgNode,
  OrgNode,
  Sample,
} from "./model";

function defaultChannelConfigs(): ChannelConfigsResponse {
  return {
    email: {
      enabled: d.platform.channels.email,
      configured: true,
      host: "smtp.example.com",
      port: 465,
      username: "neocat@example.com",
      hasPassword: true,
      from: "neocat@example.com",
      defaultTo: ["ops@example.com"],
      starttls: false,
      ssl: true,
    },
    dingtalk: {
      enabled: d.platform.channels.dingtalk,
      configured: false,
      hasWebhookUrl: false,
      hasSecret: false,
    },
    feishu: {
      enabled: d.platform.channels.feishu,
      configured: false,
      hasWebhookUrl: false,
      hasSecret: false,
    },
    telegram: {
      enabled: d.platform.channels.telegram,
      configured: false,
      hasBotToken: false,
      chatId: "",
      apiBaseUrl: "",
    },
  };
}

interface MockState {
  session: { userAccount: string; role: string } | null;
  mustChangePassword: boolean;
  accounts: Account[];
  orgs: MockOrgNode[];
  myLeaves: number[];
  dashboards: Dashboard[];
  cards: Card[];
  alerts: AlertRule[];
  platform: typeof d.platform;
  channelConfigs: ChannelConfigsResponse;
  seq: { account: number; org: number; dashboard: number; card: number; alert: number };
}

const restored = readSession();

const state: MockState = {
  session: restored ? { userAccount: restored.userAccount, role: restored.role } : null,
  mustChangePassword: restored?.mustChangePassword ?? false,
  accounts: [...d.accounts],
  orgs: d.orgs.map((org) => ({ ...org, members: [...org.members] })),
  myLeaves: [...d.myLeaves],
  dashboards: [...d.dashboards],
  cards: [...d.cards],
  alerts: [...d.alerts],
  platform: { ...d.platform, slow: { ...d.platform.slow }, channels: { ...d.platform.channels } },
  channelConfigs: defaultChannelConfigs(),
  seq: { account: 100, org: 100, dashboard: 100, card: 100, alert: 100 },
};

export function resetMockState(): void {
  state.session = null;
  state.mustChangePassword = false;
  writeSession(null);
  state.accounts = [...d.accounts];
  state.orgs = d.orgs.map((org) => ({ ...org, members: [...org.members] }));
  state.myLeaves = [...d.myLeaves];
  state.dashboards = [...d.dashboards];
  state.cards = [...d.cards];
  state.alerts = [...d.alerts];
  state.platform = { ...d.platform, slow: { ...d.platform.slow }, channels: { ...d.platform.channels } };
  state.channelConfigs = defaultChannelConfigs();
}

/** 对外返回的组织节点：成员关系只在独立端点暴露，与后端 OrgResponse 一致。 */
function publicOrg(org: MockOrgNode) {
  const { members: _members, ...rest } = org;
  return { ...rest, memberCount: org.members.length };
}

/** 对外返回的账号视图：绝不包含口令（即使是 mock）。 */
function publicAccount(account: Account) {
  const { password: _password, ...rest } = account;
  return rest;
}

function requireSession() {
  if (!state.session) {
    throw new ApiError(401, E.UNAUTHENTICATED, "未登录或会话已失效");
  }
}

function requireHasPasswordChanged() {
  if (state.mustChangePassword) {
    throw new ApiError(403, E.PASSWORD_CHANGE_REQUIRED, "必须先修改初始密码");
  }
}

function requireAdmin() {
  if (state.session?.role !== "ADMIN" && state.session?.role !== "SUPER_ADMIN") {
    throw new ApiError(403, E.FORBIDDEN, "需要管理员权限");
  }
}

function leafIds(): number[] {
  return state.orgs.filter((o) => o.leaf).map((o) => o.id);
}

function isLeaf(orgId: number): boolean {
  return leafIds().includes(orgId);
}

function requireLeafMember(orgId: number) {
  requireSession();
  if (!state.myLeaves.includes(orgId)) {
    throw new ApiError(403, E.NOT_ORG_MEMBER, "不是该组织的有效成员");
  }
}

export async function mockRequest<T>(url: string, init: { method: string; body?: string }): Promise<T> {
  const parsed = new URL(url, "http://mock.local");
  const path = parsed.pathname.replace(/^\/api/, "").replace(/\/$/, "") || "/";
  const method = init.method.toUpperCase();
  const query = parsed.searchParams;
  const body = init.body ? (JSON.parse(init.body) as Record<string, unknown>) : {};

  // ── 平台初始化与登录（匿名） ─────────────────────────────
  if (path === "/platform/init-status" && method === "GET") {
    return { initialized: state.platform.initialized } as T;
  }
  if (path === "/platform/initialize" && method === "POST") {
    if (state.platform.initialized) {
      throw new ApiError(409, E.ALREADY_INITIALIZED, "平台已初始化");
    }
    state.platform.initialized = true;
    return state.platform as T;
  }
  if (path === "/login" && method === "POST") {
    const userAccount = String(body.userAccount ?? "");
    const password = String(body.password ?? "");
    const account = state.accounts.find((a) => a.userAccount === userAccount);
    // 三种失败原因（不存在 / 口令不符 / 已禁用）统一返回同一错误码，
    // 不暴露账号是否存在（PRD 01 §4.1）
    if (!account || account.status !== "ENABLED" || account.password !== password) {
      throw new ApiError(401, E.BAD_CREDENTIALS, "用户名或密码错误");
    }
    state.session = { userAccount: account.userAccount, role: account.role };
    state.mustChangePassword = account.mustChangePassword;
    writeSession({
      userAccount: account.userAccount,
      role: account.role,
      mustChangePassword: account.mustChangePassword,
    });
    return {
      user: { userAccount: account.userAccount, role: account.role },
      mustChangePassword: account.mustChangePassword,
      entry: account.mustChangePassword
        ? { type: "PASSWORD_CHANGE" }
        : { type: "SERVICE_TRANSACTION", service: "order", kind: "TRANSACTION" },
    } as T;
  }
  if (path === "/logout" && method === "POST") {
    state.session = null;
    state.mustChangePassword = false;
    writeSession(null);
    return { ok: true } as T;
  }

  requireSession();

  if (path === "/me" && method === "GET") {
    return {
      userAccount: state.session?.userAccount,
      role: state.session?.role,
      mustChangePassword: state.mustChangePassword,
    } as T;
  }
  if (path === "/me/password" && method === "POST") {
    const oldPassword = String(body.oldPassword ?? "");
    const newPassword = String(body.newPassword ?? "");
    if (oldPassword === newPassword) {
      throw new ApiError(400, E.PASSWORD_UNCHANGED, "新密码不能与当前密码相同");
    }
    if (newPassword.length < 8) {
      throw new ApiError(400, E.PASSWORD_TOO_SHORT, "密码至少 8 位");
    }
    state.mustChangePassword = false;
    if (state.session) {
      writeSession({
        userAccount: state.session.userAccount,
        role: state.session.role,
        mustChangePassword: false,
      });
    }
    return { ok: true } as T;
  }

  // 强制改密会话只允许改密、登出、查询自身
  if (state.mustChangePassword && !["/me", "/logout", "/me/password"].includes(path)) {
    throw new ApiError(403, E.PASSWORD_CHANGE_REQUIRED, "必须先修改初始密码");
  }

  // ── 账号管理 ─────────────────────────────────────────────
  if (path === "/users" && method === "GET") {
    requireAdmin();
    return state.accounts.map(publicAccount) as T;
  }
  if (path === "/users" && method === "POST") {
    requireAdmin();
    const userAccount = String(body.userAccount ?? "");
    const password = String(body.password ?? "");
    if (password.length < 8) {
      throw new ApiError(400, E.PASSWORD_TOO_SHORT, "密码至少 8 位");
    }
    if (state.accounts.some((a) => a.userAccount === userAccount)) {
      throw new ApiError(409, E.USER_EXISTS, "账号标识已存在");
    }
    const created: Account = {
      userAccount,
      password,
      role: "USER",
      status: "ENABLED",
      mustChangePassword: true,
    };
    state.accounts.push(created);
    return publicAccount(created) as T;
  }
  if (/^\/users\/[^/]+\/password\/reset$/.test(path) && method === "POST") {
    requireAdmin();
    const account = state.accounts.find((a) => a.userAccount === decodeURIComponent(path.split("/")[2]));
    if (!account) throw new ApiError(404, E.USER_NOT_FOUND, "账号不存在");
    if (String(body.password ?? "").length < 8) {
      throw new ApiError(400, E.PASSWORD_TOO_SHORT, "密码至少 8 位");
    }
    account.mustChangePassword = true;
    return publicAccount(account) as T;
  }
  if (/^\/users\/[^/]+\/role$/.test(path) && method === "POST") {
    if (state.session?.role !== "SUPER_ADMIN") {
      throw new ApiError(403, E.FORBIDDEN, "只有超级管理员可以授予或取消 ADMIN");
    }
    const account = state.accounts.find((a) => a.userAccount === decodeURIComponent(path.split("/")[2]));
    if (!account) throw new ApiError(404, E.USER_NOT_FOUND, "账号不存在");
    account.role = body.role === "ADMIN" ? "ADMIN" : "USER";
    return publicAccount(account) as T;
  }
  if (/^\/users\/[^/]+\/(disable|enable)$/.test(path) && method === "POST") {
    requireAdmin();
    const parts = path.split("/");
    const userAccount = decodeURIComponent(parts[2]);
    const account = state.accounts.find((a) => a.userAccount === userAccount);
    if (!account) throw new ApiError(404, E.USER_NOT_FOUND, "账号不存在");
    account.status = parts[3] === "disable" ? "DISABLED" : "ENABLED";
    if (account.status === "DISABLED") {
      // 禁用即移除告警收件人；启用不恢复
      state.alerts.forEach((rule) => {
        rule.recipients = rule.recipients.filter((r) => r !== userAccount);
      });
    }
    return publicAccount(account) as T;
  }

  // ── 组织 ─────────────────────────────────────────────────
  if (path === "/orgs" && method === "GET") {
    return state.orgs.map(publicOrg) as T;
  }
  if (path === "/orgs/mine" && method === "GET") {
    return state.myLeaves as T;
  }
  if (/^\/orgs\/\d+\/members$/.test(path) && method === "GET") {
    requireAdmin();
    const id = Number(path.split("/")[2]);
    const org = state.orgs.find((o) => o.id === id);
    if (!org) throw new ApiError(404, E.ORG_NOT_FOUND, "组织不存在");
    return [...org.members] as T;
  }
  if (path === "/orgs" && method === "POST") {
    requireAdmin();
    const name = String(body.name ?? "");
    const parentId = body.parentId == null ? null : Number(body.parentId);
    if (state.orgs.some((o) => o.name === name && o.parentId === parentId)) {
      throw new ApiError(409, E.NAME_DUPLICATED, "同一父节点下已存在同名组织");
    }
    if (parentId != null) {
      const parent = state.orgs.find((o) => o.id === parentId);
      if (!parent) throw new ApiError(404, E.PARENT_ORG_NOT_FOUND, "父节点不存在");
      // 叶子若已有大盘或组织告警，禁止新增子节点
      const hasResources =
        state.dashboards.some((x) => x.orgId === parentId) ||
        state.alerts.some((r) => r.orgId === parentId);
      if (parent.leaf && hasResources) {
        throw new ApiError(422, E.LEAF_HAS_RESOURCES, "该叶子组织已存在大盘或组织告警，不能新增子节点");
      }
      parent.leaf = false;
    }
    const created: MockOrgNode = { id: ++state.seq.org, name, parentId, leaf: true, members: [] };
    state.orgs.push(created);
    return publicOrg(created) as T;
  }
  if (/^\/orgs\/\d+\/members$/.test(path) && method === "POST") {
    requireAdmin();
    const id = Number(path.split("/")[2]);
    const org = state.orgs.find((o) => o.id === id);
    if (!org) throw new ApiError(404, E.ORG_NOT_FOUND, "组织不存在");
    const userAccount = String(body.userAccount ?? "");
    if (!state.accounts.some((account) => account.userAccount === userAccount)) {
      throw new ApiError(404, E.USER_NOT_FOUND, "账号不存在");
    }
    if (!org.members.includes(userAccount)) {
      org.members.push(userAccount);
      org.members.sort();
    }
    if (org.leaf && userAccount === state.session?.userAccount) {
      state.myLeaves = Array.from(new Set([...state.myLeaves, org.id]));
    }
    return publicOrg(org) as T;
  }
  if (/^\/orgs\/\d+\/members\/[^/]+$/.test(path) && method === "DELETE") {
    requireAdmin();
    const parts = path.split("/");
    const id = Number(parts[2]);
    const userAccount = decodeURIComponent(parts[4]);
    const org = state.orgs.find((o) => o.id === id);
    if (!org) throw new ApiError(404, E.ORG_NOT_FOUND, "组织不存在");
    org.members = org.members.filter((m: string) => m !== userAccount);
    // 撤权后该账号不再经由本节点继承叶子；自身是叶子且成员是当前账号时立即失效
    if (userAccount === state.session?.userAccount) {
      const inherited = state.orgs.some(
        (o) => o.leaf && o.members.includes(userAccount),
      );
      if (!inherited) {
        state.myLeaves = state.myLeaves.filter((leafId) => leafId !== id);
      }
    }
    return { ok: true } as T;
  }
  if (/^\/orgs\/\d+\/rename$/.test(path) && method === "POST") {
    requireAdmin();
    const id = Number(path.split("/")[2]);
    const org = state.orgs.find((o) => o.id === id);
    if (!org) throw new ApiError(404, E.ORG_NOT_FOUND, "组织不存在");
    const name = String(body.name ?? "");
    if (state.orgs.some((o) => o.id !== id && o.name === name && o.parentId === org.parentId)) {
      throw new ApiError(409, E.NAME_DUPLICATED, "同一父节点下已存在同名组织");
    }
    org.name = name;
    return publicOrg(org) as T;
  }
  if (/^\/orgs\/\d+\/deletion-preview$/.test(path) && method === "GET") {
    requireAdmin();
    const id = Number(path.split("/")[2]);
    const org = state.orgs.find((o) => o.id === id);
    if (!org) throw new ApiError(404, E.ORG_NOT_FOUND, "组织不存在");
    const dashboards = state.dashboards.filter((x) => x.orgId === id);
    return {
      orgName: org.name,
      dashboards: dashboards.map((x) => ({
        id: x.id,
        name: x.name,
        cardCount: state.cards.filter((c) => c.dashboardId === x.id).length,
      })),
      alertRuleCount: state.alerts.filter((r) => r.orgId === id).length,
      memberCount: org.members.length,
    } as T;
  }
  if (/^\/orgs\/\d+$/.test(path) && method === "DELETE") {
    requireAdmin();
    const id = Number(path.split("/")[2]);
    if (state.orgs.some((o) => o.parentId === id)) {
      throw new ApiError(409, E.HAS_CHILDREN, "非叶子节点存在子节点，禁止删除");
    }
    const org = state.orgs.find((o) => o.id === id);
    if (!org) throw new ApiError(404, E.ORG_NOT_FOUND, "组织不存在");
    if (query.get("confirmName") !== org.name) {
      throw new ApiError(409, E.CONFIRM_NAME_MISMATCH, "二次确认名称不匹配");
    }
    // 原子级联删除大盘、卡片与组织告警
    state.dashboards = state.dashboards.filter((x) => x.orgId !== id);
    state.cards = state.cards.filter((c) => state.dashboards.some((x) => x.id === c.dashboardId));
    state.alerts = state.alerts.filter((r) => r.orgId !== id);
    state.orgs = state.orgs.filter((o) => o.id !== id);
    state.myLeaves = state.myLeaves.filter((x) => x !== id);
    return { ok: true } as T;
  }

  // ── 目录 ─────────────────────────────────────────────────
  if (path === "/services" && method === "GET") {
    return d.services as T;
  }
  if (/^\/services\/[^/]+\/instances$/.test(path) && method === "GET") {
    const service = path.split("/")[2];
    const found = d.services.find((s) => s.name === service);
    return (found?.instances ?? []) as T;
  }

  // ── 报表 ─────────────────────────────────────────────────
  if (path === "/reports/transaction/types" && method === "GET") {
    return d.transactionTypes as T;
  }
  if (path === "/reports/transaction/names" && method === "GET") {
    const type = query.get("type") ?? "URL";
    return d.namesInWindow("TRANSACTION", type, query.get("range") ?? "RECENT_1H") as T;
  }
  if (path === "/reports/event/types" && method === "GET") {
    return d.eventTypes as T;
  }
  if (path === "/reports/event/names" && method === "GET") {
    const type = query.get("type") ?? "business";
    return d.namesInWindow("EVENT", type, query.get("range") ?? "RECENT_1H") as T;
  }
  if (path === "/reports/problem/categories" && method === "GET") {
    return d.problemCategories as T;
  }
  if (path === "/reports/problem/names" && method === "GET") {
    const category = query.get("category") ?? "EXCEPTION";
    return (d.problemNames[category] ?? []) as T;
  }
  if (path === "/reports/series" && method === "GET") {
    const type = query.get("type") ?? "URL";
    const name = query.get("name") ?? "POST /orders";
    const stat = query.get("stat") ?? "HITS";
    const range = query.get("range") ?? "RECENT_1H";
    const bucket = query.get("bucket");
    const kind = query.get("kind") ?? "TRANSACTION";
    const mom = query.get("mom");
    const window = d.seriesWindow(range, Number(bucket) || 0, d.now);
    const seed = `${type}${name}${stat}`.length;
    const base = 40 + (seed % 60);
    return {
      service: query.get("service") ?? "order",
      kind,
      type,
      name,
      stat,
      bucketSeconds: window.bucketSeconds,
      points: d.seriesInWindow(d.now, window, base),
      // 环比：按整日偏移生成对比窗口，桶数与当前窗口一致（桶序号对齐）
      mom: mom && d.momSupported(kind) ? { kind: mom, points: d.momPoints(window, mom, base) } : null,
    } as T;
  }
  if (path === "/reports/heartbeat/metrics" && method === "GET") {
    return d.heartbeatMetrics as T;
  }
  if (path === "/reports/heartbeat/series" && method === "GET") {
    const metric = query.get("metric") ?? "heap-used";
    const range = query.get("range") ?? "RECENT_1H";
    const instances = (query.get("instances") ?? "").split(",").filter(Boolean);
    return {
      service: query.get("service") ?? "order",
      metric,
      bucketSeconds: d.seriesWindow(range, 0, d.now).bucketSeconds,
      series: d.heartbeatSeriesFor(metric, range, instances),
      // 一期不做 Heartbeat 环比（PRD 03 §10）
      mom: null,
    } as T;
  }
  if (path === "/reports/heartbeat/instances" && method === "GET") {
    const metric = query.get("metric") ?? "heap-used";
    const range = query.get("range") ?? "RECENT_1H";
    return d.heartbeatInstancesFor(metric, range) as T;
  }
  if (path === "/reports/metric/list" && method === "GET") {
    return d.metricList as T;
  }
  // Frontend/mock-only Metric count contract; no fallback to generic fake series.
  if (path === "/reports/metric/metrics" && method === "GET") {
    return metricsForService(query.get("service") ?? "order") as T;
  }
  if ((path === "/reports/metric/labels" || path === "/reports/metric/count") && method === "GET") {
    const service = query.get("service") ?? "order";
    const metric = query.get("metric") ?? "";
    if (!metricsForService(service).some((item) => item.name === metric)) {
      throw new ApiError(404, E.NOT_FOUND, "当前服务没有该 Metric");
    }
    if (path === "/reports/metric/labels") return metricLabels(metric) as T;
    return metricCount(metric, query.get("range") ?? "RECENT_1H", decodeFilters(query.get("filters")), d.now,
      query.get("mockMetric") ?? undefined) as T;
  }
  if (path === "/reports/dependency/downstream" && method === "GET") {
    return d.dependencies.downstream as T;
  }
  if (path === "/reports/dependency/upstream" && method === "GET") {
    return d.dependencies.upstream as T;
  }
  if (path === "/reports/samples" && method === "GET") {
    // Problem 页要按聚合键展示取样条带：有 name 且 kind=PROBLEM 时按 name 生成，
    // 否则保持固定的 30 条样例（Transaction/Event 趋势页依赖它）。
    // 条数取该聚合名的总次数与 30 的较小值，与真实口径一致。
    const name = query.get("name");
    const kind = query.get("kind");
    const type = query.get("type");
    const scoped = name && kind === "PROBLEM";
    if (scoped) {
      const total = d.problemNames[type ?? ""]?.find((row) => row.name === name)?.total ?? 30;
      return d.samplesForName(name, total) as T;
    }
    return d.samples as T;
  }
  if (/^\/message-trees\/[^/]+$/.test(path) && method === "GET") {
    const messageId = decodeURIComponent(path.split("/")[2]);
    const known = [...d.samples, ...d.problemSampleIndex()].find((s) => s.messageId === messageId);
    if (known && !known.traceAvailable) {
      throw new ApiError(410, E.TRACE_EXPIRED, "原始树已超过留存期，不可打开");
    }
    const preset = d.messageTrees[messageId];
    if (preset) {
      return preset as T;
    }
    if (messageId === "not-found") {
      throw new ApiError(404, E.TRACE_NOT_FOUND, "未找到对应的 MessageTree");
    }
    return { ...d.orderMessageTree, messageId } as T;
  }
  if (/^\/traces\/[^/]+$/.test(path) && method === "GET") {
    const id = decodeURIComponent(path.split("/")[2]);
    const known = [...d.samples, ...d.problemSampleIndex()].find((s) => s.messageId === id);
    if (known && !known.traceAvailable) {
      throw new ApiError(410, E.TRACE_EXPIRED, "原始树已超过留存期，不可打开");
    }
    if (id === "not-found") {
      throw new ApiError(404, E.TRACE_NOT_FOUND, "未找到对应的 Trace");
    }
    const focusMessageId = id === d.SAMPLE_TRACE_ID ? null : id;
    return { ...d.trace, focusMessageId } as T;
  }

  // ── 大盘与卡片 ───────────────────────────────────────────
  if (path === "/dashboards" && method === "GET") {
    const orgId = query.get("orgId");
    const list = orgId
      ? state.dashboards.filter((x) => x.orgId === Number(orgId))
      : state.dashboards.filter((x) => state.myLeaves.includes(x.orgId));
    return list as T;
  }
  if (path === "/dashboards" && method === "POST") {
    const orgId = Number(body.orgId);
    if (!isLeaf(orgId)) throw new ApiError(409, E.NOT_LEAF, "只有叶子组织可以挂载大盘");
    requireLeafMember(orgId);
    const created: Dashboard = { id: ++state.seq.dashboard, orgId, name: String(body.name ?? "新大盘") };
    state.dashboards.push(created);
    return created as T;
  }
  if (/^\/dashboards\/\d+\/rename$/.test(path) && method === "POST") {
    const id = Number(path.split("/")[2]);
    const board = state.dashboards.find((x) => x.id === id);
    if (!board) throw new ApiError(404, E.DASHBOARD_NOT_FOUND, "大盘不存在");
    requireLeafMember(board.orgId);
    board.name = String(body.name ?? board.name);
    return board as T;
  }
  if (/^\/dashboards\/\d+$/.test(path) && method === "DELETE") {
    const id = Number(path.split("/")[2]);
    const board = state.dashboards.find((x) => x.id === id);
    if (!board) throw new ApiError(404, E.DASHBOARD_NOT_FOUND, "大盘不存在");
    requireLeafMember(board.orgId);
    const removedCardIds = state.cards.filter((c) => c.dashboardId === id).map((c) => c.id);
    state.cards = state.cards.filter((c) => c.dashboardId !== id);
    state.dashboards = state.dashboards.filter((x) => x.id !== id);
    state.alerts
      .filter((r) => r.target.kind === "CARD_RESULT" && removedCardIds.includes(r.target.cardId))
      .forEach((r) => {
        r.enabled = false;
        r.invalid = true;
      });
    return { ok: true } as T;
  }
  if (/^\/dashboards\/\d+\/cards$/.test(path) && method === "POST") {
    const dashboardId = Number(path.split("/")[2]);
    const dashboard = state.dashboards.find((x) => x.id === dashboardId);
    if (!dashboard) throw new ApiError(404, E.DASHBOARD_NOT_FOUND, "大盘不存在");
    requireLeafMember(dashboard.orgId);
    const formula = String(body.formula ?? "hits");
    validateFormula(formula);
    const created: Card = {
      id: ++state.seq.card,
      dashboardId,
      service: String(body.service ?? "order"),
      targetKind: String(body.targetKind ?? "TRANSACTION"),
      targetType: String(body.targetType ?? "URL"),
      targetName: String(body.targetName ?? "POST /orders"),
      metricLabels: body.metricLabels == null ? null : String(body.metricLabels),
      formula,
      unit: inferUnit(formula),
      timeRange: String(body.timeRange ?? "RECENT_24H"),
      thresholdLines: (body.thresholdLines as Card["thresholdLines"]) ?? [],
    };
    state.cards.push(created);
    return created as T;
  }
  if (path === "/cards" && method === "GET") {
    const dashboardId = query.get("dashboardId");
    const list = dashboardId
      ? state.cards.filter((c) => c.dashboardId === Number(dashboardId))
      : state.cards;
    return list as T;
  }
  if (/^\/cards\/\d+$/.test(path) && method === "POST") {
    const cardId = Number(path.split("/")[2]);
    const card = state.cards.find((c) => c.id === cardId);
    if (!card) throw new ApiError(404, E.CARD_NOT_FOUND, "卡片不存在");
    const dashboard = state.dashboards.find((x) => x.id === card.dashboardId);
    if (dashboard) requireLeafMember(dashboard.orgId);
    const formula = String(body.formula ?? card.formula);
    validateFormula(formula);
    if (body.service !== undefined) card.service = String(body.service);
    if (body.targetKind !== undefined) card.targetKind = String(body.targetKind);
    if (body.targetType !== undefined) card.targetType = String(body.targetType);
    if (body.targetName !== undefined) card.targetName = String(body.targetName);
    if (body.metricLabels !== undefined) card.metricLabels = body.metricLabels == null ? null : String(body.metricLabels);
    card.formula = formula;
    card.unit = inferUnit(formula);
    card.timeRange = String(body.timeRange ?? card.timeRange);
    card.thresholdLines = (body.thresholdLines as Card["thresholdLines"]) ?? card.thresholdLines;
    // 公式变更 → 关联组织告警跟随新公式、关闭、窗口清零
    state.alerts
      .filter((r) => r.target.kind === "CARD_RESULT" && r.target.cardId === cardId)
      .forEach((r) => {
        r.enabled = false;
      });
    return card as T;
  }
  if (/^\/cards\/\d+$/.test(path) && method === "DELETE") {
    const cardId = Number(path.split("/")[2]);
    const card = state.cards.find((c) => c.id === cardId);
    if (!card) throw new ApiError(404, E.CARD_NOT_FOUND, "卡片不存在");
    state.cards = state.cards.filter((c) => c.id !== cardId);
    // 卡片删除 → 关联规则失效但保留配置
    state.alerts
      .filter((r) => r.target.kind === "CARD_RESULT" && r.target.cardId === cardId)
      .forEach((r) => {
        r.enabled = false;
        r.invalid = true;
      });
    return { ok: true } as T;
  }
  if (/^\/cards\/\d+\/series$/.test(path) && method === "GET") {
    const cardId = Number(path.split("/")[2]);
    const card = state.cards.find((c) => c.id === cardId);
    if (!card) throw new ApiError(404, E.CARD_NOT_FOUND, "卡片不存在");
    return {
      cardId,
      formula: card.formula,
      unit: card.unit,
      thresholdLines: card.thresholdLines,
      bucketSeconds: 600,
      points: d.buildSeries(d.now, card.targetType, card.targetName, card.formula),
      // 当前 mock 不计算真实公式除零；契约要求即使没有除零点也输出数组。
      isUndefined: [],
    } as T;
  }
  if (path === "/dashboards/targets" && method === "GET") {
    const orgId = Number(query.get("orgId"));
    requireLeafMember(orgId);
    const dashboards = state.dashboards.filter((x) => x.orgId === orgId);
    const targets: unknown[] = [];
    dashboards.forEach((x) => {
      state.cards
        .filter((c) => c.dashboardId === x.id)
        .forEach((c) => {
          const stats = Array.from(
            new Set(
              (c.formula.match(/hits|failures|failureRate|qps|avgDuration|tp\d+/gi) ?? []).map((s) =>
                s === "failureRate" ? "FAILURE_RATE" : s === "avgDuration" ? "AVG" : s.toUpperCase()
              )
            )
          );
          targets.push({
            kind: "CARD_RESULT",
            cardId: c.id,
            service: c.service,
            targetKind: c.targetKind,
            targetType: c.targetType,
            targetName: c.targetName,
            stats,
          });
          stats.forEach((stat) => {
            targets.push({
              kind: "RAW_STAT",
              cardId: 0,
              service: c.service,
              targetKind: c.targetKind,
              targetType: c.targetType,
              targetName: c.targetName,
              stats: [stat],
            });
          });
        });
    });
    return targets as T;
  }

  // ── 告警 ─────────────────────────────────────────────────
  if (path === "/alerts/channels" && method === "GET") {
    return [
      { channel: "EMAIL", available: state.platform.channels.email && state.channelConfigs.email.configured },
      { channel: "DINGTALK", available: state.platform.channels.dingtalk && state.channelConfigs.dingtalk.configured },
      { channel: "FEISHU", available: state.platform.channels.feishu && state.channelConfigs.feishu.configured },
      { channel: "TELEGRAM", available: state.platform.channels.telegram && state.channelConfigs.telegram.configured },
    ] as T;
  }
  if (path === "/alerts" && method === "GET") {
    const scope = query.get("scope");
    const orgId = query.get("orgId");
    let list = state.alerts;
    if (orgId) {
      requireLeafMember(Number(orgId));
      list = list.filter((r) => r.orgId === Number(orgId));
    } else {
      list = list.filter((r) => r.scope !== "ORGANIZATION" || (r.orgId != null && state.myLeaves.includes(r.orgId)));
      if (scope) list = list.filter((r) => r.scope === scope);
    }
    return list as T;
  }
  if (path === "/alerts/preview" && method === "POST") {
    if (typeof body.scenario === "string" && d.previewResults[body.scenario]) {
      return d.previewResults[body.scenario] as T;
    }
    const conditions = Array.isArray(body.conditions) ? (body.conditions as { threshold?: number }[]) : [];
    const firstThreshold = conditions[0]?.threshold;
    if (firstThreshold === undefined || firstThreshold === null || Number.isNaN(Number(firstThreshold))) {
      throw new ApiError(400, E.INVALID_PARAM, "threshold 不能为空");
    }
    const variant = Number(firstThreshold) <= 0 ? "INSUFFICIENT_DATA" : Number(firstThreshold) >= 1000 ? "NO_TRIGGER" : "TRIGGER";
    return d.previewResults[variant] as T;
  }
  if (path === "/alerts" && method === "POST") {
    const scope = (body.scope as AlertRule["scope"]) ?? "SERVICE";
    const orgId = body.orgId == null ? null : Number(body.orgId);
    if (scope === "ORGANIZATION") {
      if (orgId == null) throw new ApiError(400, E.ALERT_ORG_REQUIRED, "组织告警必须指定叶子组织");
      requireLeafMember(orgId);
    }
    const created: AlertRule = {
      id: ++state.seq.alert,
      scope,
      orgId,
      name: String(body.name ?? "新规则"),
      description: String(body.description ?? ""),
      target: body.target as AlertRule["target"],
      combinator: (body.combinator as AlertRule["combinator"]) ?? "AND",
      windowPoints: Number(body.windowPoints ?? 3),
      conditions: (body.conditions as AlertRule["conditions"]) ?? [],
      recipients: (body.recipients as string[]) ?? [],
      channels: (body.channels as string[]) ?? [],
      // 保存后一律关闭
      enabled: false,
      invalid: false,
    };
    state.alerts.push(created);
    return created as T;
  }
  if (/^\/alerts\/\d+$/.test(path) && method === "POST") {
    const id = Number(path.split("/")[2]);
    const rule = state.alerts.find((r) => r.id === id);
    if (!rule) throw new ApiError(404, E.NOT_FOUND, "规则不存在");
    rule.scope = (body.scope as AlertRule["scope"]) ?? rule.scope;
    rule.orgId = body.orgId == null ? null : Number(body.orgId);
    rule.name = String(body.name ?? rule.name);
    rule.description = String(body.description ?? rule.description ?? "");
    if (body.target) rule.target = body.target as AlertRule["target"];
    rule.combinator = (body.combinator as AlertRule["combinator"]) ?? rule.combinator;
    rule.windowPoints = Number(body.windowPoints ?? rule.windowPoints);
    if (body.conditions) rule.conditions = body.conditions as AlertRule["conditions"];
    if (body.recipients) rule.recipients = body.recipients as string[];
    if (body.channels) rule.channels = body.channels as string[];
    rule.enabled = false;
    rule.invalid = false;
    return rule as T;
  }
  if (/^\/alerts\/\d+\/(enable|disable)$/.test(path) && method === "POST") {
    const parts = path.split("/");
    const rule = state.alerts.find((r) => r.id === Number(parts[2]));
    if (!rule) throw new ApiError(404, E.NOT_FOUND, "规则不存在");
    rule.enabled = parts[3] === "enable";
    return rule as T;
  }
  if (/^\/alerts\/\d+$/.test(path) && method === "DELETE") {
    state.alerts = state.alerts.filter((r) => r.id !== Number(path.split("/")[2]));
    return { ok: true } as T;
  }

  // ── 平台配置 ─────────────────────────────────────────────
  if (path === "/platform" && method === "GET") {
    return state.platform as T;
  }
  if (path === "/platform/slow-thresholds" && method === "PUT") {
    requireAdmin();
    state.platform.slow = {
      url: Number(body.url ?? state.platform.slow.url),
      sql: Number(body.sql ?? state.platform.slow.sql),
      call: Number(body.call ?? state.platform.slow.call),
      cache: Number(body.cache ?? state.platform.slow.cache),
    };
    return state.platform as T;
  }
  if (path === "/platform/channels/configs" && method === "GET") {
    requireAdmin();
    return structuredClone(state.channelConfigs) as T;
  }
  if (path === "/platform/channels" && method === "PUT") {
    requireAdmin();
    const emailCfg = body.emailConfig as Record<string, unknown> | undefined;
    if (emailCfg) {
      const host = String(emailCfg.host ?? "").trim();
      const port = Number(emailCfg.port ?? 465);
      const from = String(emailCfg.from ?? "").trim();
      const hasPassword = Boolean(String(emailCfg.password ?? "").trim()) || state.channelConfigs.email.hasPassword;
      const defaultTo = Array.isArray(emailCfg.defaultTo)
        ? (emailCfg.defaultTo as unknown[]).map((v) => String(v).trim()).filter(Boolean)
        : state.channelConfigs.email.defaultTo;
      state.channelConfigs.email = {
        ...state.channelConfigs.email,
        host,
        port,
        username: String(emailCfg.username ?? "").trim(),
        hasPassword,
        from,
        defaultTo,
        starttls: Boolean(emailCfg.starttls),
        ssl: Boolean(emailCfg.ssl),
        configured: Boolean(host && port >= 1 && port <= 65535 && from.includes("@")),
      };
    }
    const dingCfg = body.dingtalkConfig as Record<string, unknown> | undefined;
    if (dingCfg) {
      const hasWebhookUrl = Boolean(String(dingCfg.webhookUrl ?? "").trim()) || state.channelConfigs.dingtalk.hasWebhookUrl;
      const hasSecret = Boolean(String(dingCfg.secret ?? "").trim()) || state.channelConfigs.dingtalk.hasSecret;
      state.channelConfigs.dingtalk = {
        ...state.channelConfigs.dingtalk,
        hasWebhookUrl,
        hasSecret,
        configured: hasWebhookUrl,
      };
    }
    const feishuCfg = body.feishuConfig as Record<string, unknown> | undefined;
    if (feishuCfg) {
      const hasWebhookUrl = Boolean(String(feishuCfg.webhookUrl ?? "").trim()) || state.channelConfigs.feishu.hasWebhookUrl;
      const hasSecret = Boolean(String(feishuCfg.secret ?? "").trim()) || state.channelConfigs.feishu.hasSecret;
      state.channelConfigs.feishu = {
        ...state.channelConfigs.feishu,
        hasWebhookUrl,
        hasSecret,
        configured: hasWebhookUrl,
      };
    }
    const tgCfg = body.telegramConfig as Record<string, unknown> | undefined;
    if (tgCfg) {
      const hasBotToken = Boolean(String(tgCfg.botToken ?? "").trim()) || state.channelConfigs.telegram.hasBotToken;
      const chatId = String(tgCfg.chatId ?? "").trim();
      const apiBaseUrl = String(tgCfg.apiBaseUrl ?? "").trim();
      state.channelConfigs.telegram = {
        ...state.channelConfigs.telegram,
        hasBotToken,
        chatId,
        apiBaseUrl,
        configured: Boolean(hasBotToken && chatId),
      };
    }

    const emailEnabled = Boolean(body.email);
    const dingtalkEnabled = Boolean(body.dingtalk);
    const feishuEnabled = Boolean(body.feishu);
    const telegramEnabled = Boolean(body.telegram);

    state.platform.channels = {
      email: emailEnabled,
      dingtalk: dingtalkEnabled,
      feishu: feishuEnabled,
      telegram: telegramEnabled,
    };
    state.channelConfigs.email.enabled = emailEnabled;
    state.channelConfigs.dingtalk.enabled = dingtalkEnabled;
    state.channelConfigs.feishu.enabled = feishuEnabled;
    state.channelConfigs.telegram.enabled = telegramEnabled;
    return state.platform as T;
  }
  if (/^\/platform\/channels\/[^/]+\/test$/.test(path) && method === "POST") {
    requireAdmin();
    const channel = decodeURIComponent(path.split("/")[3]).toUpperCase();
    const map: Record<string, { configured: boolean }> = {
      EMAIL: state.channelConfigs.email,
      DINGTALK: state.channelConfigs.dingtalk,
      FEISHU: state.channelConfigs.feishu,
      TELEGRAM: state.channelConfigs.telegram,
    };
    const target = map[channel];
    if (!target) {
      throw new ApiError(400, E.INVALID_PARAM, `不支持的通知通道：${channel}`);
    }
    if (!target.configured) {
      return { ok: false, message: "该通道尚未保存有效配置，无法测试发送" } as T;
    }
    return { ok: true, message: `测试消息发送成功（mock: ${channel}）` } as T;
  }

  throw new ApiError(404, E.NOT_FOUND, `mock 未实现的接口：${method} ${path}`);
}

function inferUnit(formula: string): string {
  const lower = formula.toLowerCase();
  if (lower.includes("failurerate") || lower.includes("/")) return "RATE";
  if (/tp\d+|avgduration|min|max/.test(lower)) return "DURATION";
  if (/hits|failures|qps/.test(lower)) return "COUNT";
  return "NUMBER";
}

/** 公式单位校验（与后端 FormulaParser 同规则的关键子集）。 */
function validateFormula(formula: string): void {
  const trimmed = formula.trim();
  if (!trimmed) {
    throw new ApiError(400, E.FORMULA_INVALID, "公式不能为空");
  }
  if (/[;>]|if\s*\(|\./.test(trimmed)) {
    throw new ApiError(400, E.FORMULA_INVALID, "公式包含不支持的语法");
  }
  if (/^\s*(tp\d+|avgDuration|min|max)\s*[+-]\s*(hits|failures|qps|failureRate)\s*$/.test(trimmed)
      || /^\s*(hits|failures|qps|failureRate)\s*[+-]\s*(tp\d+|avgDuration|min|max)\s*$/.test(trimmed)) {
    throw new ApiError(400, E.UNIT_MISMATCH, "耗时与次数不能直接相加减");
  }
  if (/^[^a-zA-Z0-9(]*$/.test(trimmed)) {
    throw new ApiError(400, E.FORMULA_INVALID, "公式无有效统计项");
  }
}

export type { Sample };
