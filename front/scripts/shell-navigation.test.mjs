import assert from "node:assert/strict";
import { test } from "node:test";
import { compileComponentTemplate, setupComponent } from "./sfc-setup.mjs";
import { filterServicesFuzzy, fuzzyScore } from "../src/domain/service-search.ts";

const serviceSearchDep = { filterServicesFuzzy, fuzzyScore };

test("报表导航首字母大写，路由仍使用小写路径", () => {
  const state = setupComponent("../src/views/ShellView.vue", {}, {
    "vue-router": {
      useRoute: () => ({ params: { service: "order" }, path: "/svc/order/heartbeat" }),
      useRouter: () => ({ push: async () => {} }),
    },
    "../api": { api: async () => [] },
    "../domain/service-search": serviceSearchDep,
  });

  assert.deepEqual(Array.from(state.domains, (domain) => domain.label), [
    "Transaction", "Event", "Problem", "Heartbeat", "Metric", "Dependency",
  ]);
  for (const domain of state.domains) {
    assert.equal(state.domainPath(domain.kind), `/svc/order/${domain.kind.toLowerCase()}`);
  }
  assert.equal(state.kind.value, "HEARTBEAT");
  assert.equal(state.isServiceRoute.value, true);
});

test("Trace / 组织大盘 / 告警已挪入侧边栏全局导航，且在全局页不会误高亮服务域", () => {
  const state = setupComponent("../src/views/ShellView.vue", {}, {
    "vue-router": {
      useRoute: () => ({ params: {}, path: "/trace/4bf92f3577b34da6a3ce929d0e0e4736" }),
      useRouter: () => ({ push: async () => {} }),
    },
    "../api": { api: async () => [] },
    "../domain/service-search": serviceSearchDep,
  });

  assert.deepEqual(
    Array.from(state.globalNavItems, (item) => [item.label, item.to]),
    [
      ["Trace 查询", "/trace"],
      ["组织大盘", "/dashboards"],
      ["告警", "/alerts"],
    ],
  );
  assert.equal(state.isServiceRoute.value, false);
  assert.equal(state.isGlobalActive("/trace"), true);
  assert.equal(state.isGlobalActive("/dashboards"), false);
  assert.equal(state.isGlobalActive("/alerts"), false);
});

test("服务下拉选择器支持模糊检索（精确 / 前缀 / 子串 / 有序子序列）并按分值排序", () => {
  const services = [
    { name: "gateway", instances: ["10.0.0.1"] },
    { name: "order", instances: ["10.0.0.2", "10.0.0.3"] },
    { name: "order-service", instances: ["10.0.0.4"] },
    { name: "pay", instances: ["10.0.0.5"] },
    { name: "payment-notify", instances: ["10.0.0.6"] },
  ];

  // 子序列模糊匹配：gw -> gateway
  assert.deepEqual(filterServicesFuzzy(services, "gw").map((s) => s.name), ["gateway"]);

  // 词边界子序列模糊匹配：os -> order-service
  assert.deepEqual(filterServicesFuzzy(services, "os").map((s) => s.name), ["order-service"]);

  // 大小写不敏感 + 精确优先于前缀：ORD -> order, order-service
  assert.deepEqual(filterServicesFuzzy(services, "ORD").map((s) => s.name), ["order", "order-service"]);

  // 子序列匹配：py -> pay 优先于 payment-notify
  assert.deepEqual(filterServicesFuzzy(services, "py").map((s) => s.name), ["pay", "payment-notify"]);

  // 无匹配
  assert.deepEqual(filterServicesFuzzy(services, "zzz"), []);
});

test("在顶栏服务下拉选择服务时保持当前监控域，全局页切换则进入 Transaction", async () => {
  const pushed = [];
  const state = setupComponent("../src/views/ShellView.vue", {}, {
    "vue-router": {
      useRoute: () => ({ params: { service: "order" }, path: "/svc/order/problem" }),
      useRouter: () => ({ push: async (to) => { pushed.push(to); } }),
    },
    "../api": { api: async () => [] },
    "../domain/service-search": serviceSearchDep,
  });

  state.services.value = [
    { name: "order", instances: ["10.0.0.1"] },
    { name: "gateway", instances: ["10.0.0.2"] },
  ];
  state.serviceMenuOpen.value = true;
  state.q.value = "gw";
  assert.deepEqual(state.filteredServices.value.map((s) => s.name), ["gateway"]);

  await state.selectService("gateway");
  assert.deepEqual(pushed, ["/svc/gateway/problem"]);
  assert.equal(state.serviceMenuOpen.value, false);
  assert.equal(state.q.value, "");

  // 从全局 Trace 页选择服务时进入 transaction 报表
  const pushedFromGlobal = [];
  const globalState = setupComponent("../src/views/ShellView.vue", {}, {
    "vue-router": {
      useRoute: () => ({ params: {}, path: "/trace" }),
      useRouter: () => ({ push: async (to) => { pushedFromGlobal.push(to); } }),
    },
    "../api": { api: async () => [] },
    "../domain/service-search": serviceSearchDep,
  });
  await globalState.selectService("pay");
  assert.deepEqual(pushedFromGlobal, ["/svc/pay/transaction"]);
});

test("ShellView 模板结构：顶栏移除 product-nav、左侧放置服务模糊下拉、侧边栏移除 SERVICES 列表", () => {
  const { source, compiled } = compileComponentTemplate("../src/views/ShellView.vue", "shell-nav-test");
  assert.equal(compiled.errors.length, 0, `模板编译不应报错: ${compiled.errors.join("; ")}`);
  assert.equal(source.includes("product-nav"), false, "顶栏不应再包含 product-nav");
  assert.equal(source.includes("rail-apps"), false, "侧边栏不应再包含旧 SERVICES 列表");
  assert.equal(source.includes("service-picker"), true, "顶栏左侧应包含服务下拉选择器");
  assert.equal(source.includes("globalNavItems"), true, "侧边栏应渲染全局导航入口");
});
