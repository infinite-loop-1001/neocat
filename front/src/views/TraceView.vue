<template>
  <section class="workspace-panel trace-panel">
    <PageHeader title="Trace 查询" :breadcrumb="summary.servicePath.length ? summary.servicePath.join(' → ') : '跨服务调用链'">
      <form class="trace-search-bar" @submit.prevent="submitSearch">
        <input
          v-model="queryInput"
          class="field mono trace-search-input"
          placeholder="输入 W3C traceId（32 位十六进制）或 messageId"
          aria-label="输入 traceId 或 messageId"
        />
        <button class="btn btn-primary" type="submit">查询 Trace</button>
      </form>
    </PageHeader>

    <div v-if="!activeId" class="trace-empty-guide">
      <p class="muted" style="margin: 0">
        按 <strong>W3C traceId</strong>（或任意服务的 <strong>messageId</strong>）合并查看完整跨服务调用链。下游 MessageTree 嵌套于对应 CALL 节点之下。
      </p>
      <div v-if="isMock" class="trace-sample-shortcut">
        <span class="muted small">快速体验示例链路：</span>
        <button class="btn btn-ghost btn-sm mono" type="button" @click="openTraceById(SAMPLE_TRACE_ID)">
          {{ SAMPLE_TRACE_ID }}
        </button>
      </div>
    </div>

    <p v-else-if="expired" class="banner-danger">
      该 Trace 原始树已超过 7 天留存期，汇总仍可查，但不可打开。
    </p>
    <p v-else-if="notFound" class="banner-warn">
      未找到与 <code>{{ activeId }}</code> 对应的 Trace 记录。
    </p>

    <template v-else-if="trace">
      <p v-if="trace.truncated" class="banner-warn">
        该 Trace 规模超过展示保护上限，已按节点数截断部分深层子树。
      </p>

      <div v-if="trace.roots.length" class="trace-meta-chips">
        <span class="meta-chip">
          <span>Trace ID:</span>
          <strong>{{ trace.traceId }}</strong>
          <button class="meta-chip-copy" type="button" @click="copyText(trace.traceId, 'Trace ID')">复制</button>
        </span>
        <span class="meta-chip">
          <span>Duration:</span>
          <strong>{{ summary.totalDurationMs }} ms</strong>
        </span>
        <span class="meta-chip">
          <span>Services / Trees:</span>
          <strong>{{ summary.serviceCount }} 服务 · {{ summary.messageTreeCount }} 棵树</strong>
        </span>
        <span class="meta-chip">
          <span>Nodes:</span>
          <strong>{{ summary.nodeCount }}</strong>
        </span>
        <span class="meta-chip">
          <span>Anomalies:</span>
          <strong :class="{ 'num-danger': summary.anomalyCount > 0 }">{{ summary.anomalyCount }}</strong>
        </span>
        <span
          v-if="summary.bottleneck"
          class="trace-bottleneck-pill"
          :title="`${summary.bottleneck.service} · ${summary.bottleneck.name} (${summary.bottleneck.durationMs} ms)`"
        >
          关键瓶颈：{{ summary.bottleneck.name }} ({{ summary.bottleneck.durationMs }} ms)
        </span>
      </div>

      <div class="table-toolbar">
        <div class="table-toolbar-group">
          <input
            v-model="nodeSearch"
            class="field"
            type="search"
            placeholder="搜索服务、节点名、SQL 或异常..."
            aria-label="搜索调用节点"
          />
          <div class="preset-group" role="group" aria-label="状态筛选">
            <button class="preset-btn" :class="{ 'is-active': modeFilter === 'ALL' }" type="button" @click="modeFilter = 'ALL'">All</button>
            <button class="preset-btn" :class="{ 'is-active': modeFilter === 'SLOW' }" type="button" @click="modeFilter = 'SLOW'">Slow</button>
            <button class="preset-btn" :class="{ 'is-active': modeFilter === 'ERROR' }" type="button" @click="modeFilter = 'ERROR'">Errors</button>
          </div>
        </div>
        <div class="table-toolbar-group">
          <button class="btn btn-ghost btn-sm" type="button" @click="expandAll">Expand All</button>
          <button class="btn btn-ghost btn-sm" type="button" @click="collapseServiceHops">Collapse All</button>
          <button class="btn btn-ghost btn-sm" type="button" @click="exportJson">Export JSON</button>
        </div>
      </div>

      <div class="trace-frame">
        <div class="trace-root-banner">
          <span>RootLogview · {{ summary.servicePath.join(" → ") || "trace" }}</span>
          <span class="muted">{{ filteredRows.length }} / {{ rows.length }} rows</span>
        </div>

        <div class="trace-ruler-head" aria-hidden="true">
          <span>Call Hierarchy</span>
          <span>Type</span>
          <span class="trace-col-dur">Duration</span>
          <span class="trace-ruler-ticks">
            <span v-for="tick in rulerTicks" :key="tick">{{ tick }}</span>
          </span>
          <span>Status &amp; Details</span>
        </div>

        <MessageNodeTable
          :rows="filteredRows"
          :root-duration-ms="summary.totalDurationMs"
          :slow-thresholds="slowThresholds"
          :cross-service="true"
          :focus-message-id="focusMessageId"
          selectable
          :selected-row-key="selectedRow?.rowKey ?? null"
          @toggle="toggleCollapse"
          @open-message-tree="openMessageTree"
          @select="selectedRow = $event"
        />
      </div>
    </template>

    <SlideDrawer
      :open="Boolean(selectedRow)"
      :title="selectedRow ? `节点详情 · ${selectedRow.node.category}` : '节点详情'"
      :subtitle="selectedRow?.node.name"
      @close="selectedRow = null"
    >
      <template v-if="selectedRow">
        <div class="trace-kv-grid">
          <div class="trace-kv-item">
            <span class="trace-kv-label">Service / Instance</span>
            <span class="trace-kv-value">{{ selectedRow.node.service }} · {{ selectedRow.node.instance || '—' }}</span>
          </div>
          <div class="trace-kv-item">
            <span class="trace-kv-label">Status</span>
            <span class="trace-kv-value">{{ selectedRow.node.status === '0' ? 'OK' : `ERROR (${selectedRow.node.status})` }}</span>
          </div>
          <div class="trace-kv-item">
            <span class="trace-kv-label">Duration</span>
            <span class="trace-kv-value">{{ selectedRow.node.kind === 'EVENT' ? '—' : `${selectedRow.node.durationMs} ms` }}</span>
          </div>
          <div class="trace-kv-item">
            <span class="trace-kv-label">Start Offset</span>
            <span class="trace-kv-value">+{{ selectedRow.relOffsetMs ?? 0 }} ms</span>
          </div>
        </div>
        <div v-if="selectedRow.node.detail || selectedRow.node.reason" class="form-field">
          <span class="field-label">Details / Statement</span>
          <pre class="trace-code-block">{{ selectedRow.node.detail || selectedRow.node.reason }}</pre>
        </div>
      </template>

      <template #footer>
        <button
          v-if="selectedRow?.node.messageId"
          class="btn btn-primary"
          type="button"
          @click="openMessageTree(selectedRow.node.messageId)"
        >
          打开单服务 MessageTree →
        </button>
        <button class="btn btn-ghost" type="button" @click="selectedRow = null">关闭</button>
      </template>
    </SlideDrawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api, ApiError } from "../api";
import { USE_MOCK } from "../config";
import MessageNodeTable from "../components/MessageNodeTable.vue";
import PageHeader from "../components/PageHeader.vue";
import SlideDrawer from "../components/SlideDrawer.vue";
import { useToast } from "../composables/useToast";
import {
  classifyNodeSeverity,
  DEFAULT_SLOW_THRESHOLDS,
  defaultCollapsedKeys,
  summarizeTrace,
  traceTreeRows,
  type SlowThresholds,
  type TreeTableRow,
} from "../domain/message-tree";
import { SAMPLE_TRACE_ID } from "../mock/dataset";
import type { PlatformProfile, TraceResponseModel } from "../mock/model";

const props = withDefaults(defineProps<{ traceId?: string }>(), { traceId: "" });

const route = useRoute();
const router = useRouter();
const toast = useToast();
const isMock = USE_MOCK;

const activeId = computed(() => (props.traceId || (route.params.traceId as string) || "").trim());
const queryInput = ref(activeId.value);
const trace = ref<TraceResponseModel | null>(null);
const expired = ref(false);
const notFound = ref(false);
const slowThresholds = ref<SlowThresholds>({ ...DEFAULT_SLOW_THRESHOLDS });
const collapsedKeys = ref<Set<string>>(new Set());
const nodeSearch = ref("");
const modeFilter = ref<"ALL" | "SLOW" | "ERROR">("ALL");
const selectedRow = ref<TreeTableRow | null>(null);

const focusMessageId = computed(() => {
  const fromQuery = typeof route.query.focus === "string" ? route.query.focus : null;
  return fromQuery || trace.value?.focusMessageId || null;
});

const rows = computed(() => traceTreeRows(trace.value?.roots ?? [], collapsedKeys.value));
const summary = computed(() => summarizeTrace(trace.value?.roots ?? [], slowThresholds.value));

const filteredRows = computed(() => {
  const kw = nodeSearch.value.trim().toLowerCase();
  return rows.value.filter((row) => {
    if (kw) {
      const hay = `${row.node.service ?? ""} ${row.node.name} ${row.node.category} ${row.node.detail ?? ""} ${row.node.reason ?? ""}`.toLowerCase();
      if (!hay.includes(kw)) return false;
    }
    if (modeFilter.value !== "ALL") {
      const sev = classifyNodeSeverity(row.node, row.depth, summary.value.totalDurationMs, slowThresholds.value);
      if (modeFilter.value === "SLOW" && sev !== "slow" && sev !== "critical") return false;
      if (modeFilter.value === "ERROR" && sev !== "error" && sev !== "critical") return false;
    }
    return true;
  });
});

const rulerTicks = computed(() => {
  const total = summary.value.totalDurationMs;
  if (total <= 0) return ["0 ms", "25%", "50%", "75%", "100%"];
  return [
    "0 ms",
    `${Math.round(total * 0.25)} ms`,
    `${Math.round(total * 0.5)} ms`,
    `${Math.round(total * 0.75)} ms`,
    `${total} ms`,
  ];
});

function toggleCollapse(rowKey: string) {
  const next = new Set(collapsedKeys.value);
  if (next.has(rowKey)) next.delete(rowKey);
  else next.add(rowKey);
  collapsedKeys.value = next;
}

function expandAll() {
  collapsedKeys.value = new Set();
}

function collapseServiceHops() {
  const next = new Set<string>();
  for (const row of traceTreeRows(trace.value?.roots ?? [])) {
    if (row.isServiceHop && row.hasChildren) next.add(row.rowKey);
  }
  collapsedKeys.value = next;
}

async function copyText(text: string, label: string) {
  try {
    await navigator.clipboard.writeText(text);
    toast.success(`已复制 ${label}`);
  } catch {
    toast.warn("浏览器未授权剪贴板复制");
  }
}

function exportJson() {
  if (!trace.value) return;
  const blob = new Blob([JSON.stringify(trace.value, null, 2)], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = `trace-${trace.value.traceId}.json`;
  a.click();
  URL.revokeObjectURL(url);
  toast.success("已导出 Trace JSON");
}

async function submitSearch() {
  const target = queryInput.value.trim();
  if (!target) return;
  await openTraceById(target);
}

async function openTraceById(id: string) {
  await router.push(`/trace/${encodeURIComponent(id)}`);
}

async function openMessageTree(messageId: string) {
  await router.push(`/message-trees/${encodeURIComponent(messageId)}`);
}

async function load() {
  queryInput.value = activeId.value;
  trace.value = null;
  selectedRow.value = null;
  expired.value = false;
  notFound.value = false;
  collapsedKeys.value = new Set();
  nodeSearch.value = "";
  modeFilter.value = "ALL";

  if (!activeId.value) return;

  try {
    const [loadedTrace, profile] = await Promise.all([
      api<TraceResponseModel>(`/traces/${encodeURIComponent(activeId.value)}`),
      api<PlatformProfile>("/platform").catch(() => null),
    ]);
    trace.value = loadedTrace;
    collapsedKeys.value = defaultCollapsedKeys(loadedTrace.roots);
    if (profile?.slow) {
      slowThresholds.value = { ...profile.slow };
    }
  } catch (e) {
    if (e instanceof ApiError && e.status === 410) {
      expired.value = true;
    } else if (e instanceof ApiError && e.status === 404) {
      notFound.value = true;
    }
  }
}

onMounted(load);
watch(activeId, load);
</script>
