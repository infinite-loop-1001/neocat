import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { useTimeScope } from "../src/composables/useTimeScope.ts";

const read = (rel) => readFileSync(new URL(rel, import.meta.url), "utf8");

test("styles.css 禁用纯白眩光、修复未定义类与变量、移除表单 880px 限宽", () => {
  const css = read("../src/styles.css").replace(/\/\*[\s\S]*?\*\//g, "");
  assert.doesNotMatch(css, /#ffffff|#fff\b/i, "styles.css 不得包含纯白 #fff/#ffffff");
  assert.doesNotMatch(css, /--text-muted/, "styles.css 不得引用未定义的 --text-muted");
  assert.match(css, /\.banner-warn\s*\{/, ".banner-warn 必须有定义");
  assert.doesNotMatch(css, /max-width:\s*880px/, "表单/预告警卡片不应再限制 880px");
  assert.match(css, /\.trace-cat-tag\s*\{[^}]*background:\s*transparent/, "TYPE 列不得带胶囊底色");
  assert.match(css, /\.trace-cat-tag\s*\{[^}]*border:\s*0/, "TYPE 列不得带边框");
});

test("图表组件使用低眩光雾面灰 tooltip，无纯白背景", () => {
  for (const file of ["../src/components/MiniChart.vue", "../src/components/ReportChart.vue"]) {
    const src = read(file);
    assert.doesNotMatch(src, /backgroundColor:\s*"#ffffff"/i, file);
    assert.match(src, /axisLine:\s*\{\s*show:\s*true/, `${file} Y 轴线应可见`);
  }
});

test("禁用 window.prompt，仪表盘与账号操作走 ConfirmDialog", () => {
  for (const file of ["../src/views/DashboardView.vue", "../src/views/UsersView.vue"]) {
    const src = read(file);
    assert.doesNotMatch(src, /window\.prompt\(/, `${file} 不应使用 window.prompt`);
    assert.match(src, /<ConfirmDialog/, `${file} 应使用 ConfirmDialog`);
  }
});

test("服务列表只显示实例数，不铺陈机器 IP 标签", () => {
  const src = read("../src/views/ServiceListView.vue");
  assert.doesNotMatch(src, /instance-chips|instance-chip/);
  assert.match(src, /<PaginationBar/);
});

test("Problem 矩阵对齐列宽、支持慢阈值筛选且无底部分页", () => {
  const src = read("../src/views/ProblemView.vue");
  assert.match(src, /slow-threshold-bar/);
  assert.match(src, /col-name/);
  assert.match(src, /col-total/);
  assert.match(src, /col-p99/);
  assert.match(src, /col-samples/);
  assert.doesNotMatch(src, /<PaginationBar/, "Problem 页不应有底部分页");
});

test("Alerts 拆分为列表页 (10a) 与独立编辑页 (10b)，无内联表单", () => {
  const list = read("../src/views/AlertsView.vue");
  const router = read("../src/router.ts");
  assert.doesNotMatch(list, /class="alert-form"/);
  assert.match(list, /<PaginationBar/);
  assert.match(list, /\/alerts\/new/);
  assert.match(router, /alerts\/new/);
  assert.match(router, /alerts\/:id\/edit/);
});

test("DashboardDetailView 显示大盘名称与完整 TimeScope，编辑走右侧 SlideDrawer", () => {
  const src = read("../src/views/DashboardDetailView.vue");
  assert.match(src, /<TimeScope/);
  assert.match(src, /dashboard-origin-tag/);
  assert.match(src, /<SlideDrawer/);
});

test("useTimeScope 跨视图共享时间范围", () => {
  const a = useTimeScope();
  const b = useTimeScope();
  a.setScope({ range: "RECENT_6H", bucketSeconds: 600 });
  assert.equal(b.range.value, "RECENT_6H");
  assert.equal(b.bucketSeconds.value, 600);
  a.resetToCurrentHour();
});
