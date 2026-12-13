<template>
  <section class="workspace-panel trace-panel">
    <header class="panel-head">
      <div class="panel-title-group">
        <h2>Trace 查询</h2>
        <span v-if="summary.servicePath.length" class="panel-breadcrumb">
          {{ summary.servicePath.join(" → ") }}
        </span>
      </div>
      <form class="trace-search-bar" @submit.prevent="submitSearch">
        <input
          v-model="queryInput"
          class="field mono trace-search-input"
          placeholder="输入 W3C traceId（32 位十六进制）或 messageId"
          aria-label="输入 traceId 或 messageId"
        />
        <button class="btn btn-primary btn-sm" type="submit">查询 Trace</button>
      </form>
    </header>

    <div v-if="!activeId" class="trace-empty-guide">
      <p class="hint">
        在此按 <strong>W3C traceId</strong>（或任意服务的 <strong>messageId</strong>）查询并合并整条跨服务调用链。下游服务的完整 MessageTree 会直接嵌入到对应调用节点（CALL Transaction）下方。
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

      <div v-if="trace.roots.length" class="trace-summary">
        <div class="trace-summary-metrics">
          <span class="trace-metric-item">
            <span>Trace ID</span>
            <span class="trace-metric-value">{{ trace.traceId }}</span>
          </span>
          <span class="trace-metric-item">
            <span>总耗时</span>
            <span class="trace-metric-value">{{ summary.totalDurationMs }} ms</span>
          </span>
          <span class="trace-metric-item">
            <span>服务 / 消息树</span>
            <span class="trace-metric-value">{{ summary.serviceCount }} 服务 · {{ summary.messageTreeCount }} 棵树</span>
          </span>
          <span class="trace-metric-item">
            <span>节点总数</span>
            <span class="trace-metric-value">{{ summary.nodeCount }}</span>
          </span>
          <span class="trace-metric-item">
            <span>异常 / 缺失</span>
            <span class="trace-metric-value" :class="{ 'is-danger': summary.anomalyCount > 0 }">
              {{ summary.anomalyCount }}
            </span>
          </span>
        </div>

        <div class="trace-summary-actions">
          <span
            v-if="summary.bottleneck"
            class="trace-bottleneck-pill"
            :title="`${summary.bottleneck.service} · ${summary.bottleneck.name} (${summary.bottleneck.durationMs} ms)`"
          >
            关键瓶颈 · 慢 + 异常：{{ summary.bottleneck.name }} ({{ summary.bottleneck.durationMs }} ms · {{ summary.bottleneck.pct.toFixed(1) }}%)
          </span>
          <button class="btn btn-ghost btn-sm" type="button" @click="expandAll">全部展开</button>
          <button class="btn btn-ghost btn-sm" type="button" @click="collapseServiceHops">折叠跨服务子树</button>
        </div>
      </div>

      <p class="hint">
        跨服务调用链由多棵独立 MessageTree 按调用节点组合而成：下游 MessageTree 直接嵌于上游 CALL 事务下方；已知调用但子树未到达显示为缺失节点，曾收到但超期显示为过期节点。点击任意服务行上的「单服务树」可只看该服务的独立 MessageTree。
      </p>

      <div class="trace-frame">
        <div class="trace-ruler-head" aria-hidden="true">
          <span>跨服务组合调用树 / 消息节点</span>
          <span>类型</span>
          <span class="trace-col-dur">耗时 &amp; 占比</span>
          <span class="trace-ruler-ticks">
            <span v-for="tick in rulerTicks" :key="tick">{{ tick }}</span>
          </span>
          <span>状态 &amp; 详情</span>
        </div>

        <MessageNodeTable
          :rows="rows"
          :root-duration-ms="summary.totalDurationMs"
          :slow-thresholds="slowThresholds"
          :cross-service="true"
          :focus-message-id="focusMessageId"
          @toggle="toggleCollapse"
          @open-message-tree="openMessageTree"
        />
      </div>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api, ApiError } from "../api";
import { USE_MOCK } from "../config";
import MessageNodeTable from "../components/MessageNodeTable.vue";
import {
  DEFAULT_SLOW_THRESHOLDS,
  defaultCollapsedKeys,
  summarizeTrace,
  traceTreeRows,
  type SlowThresholds,
} from "../domain/message-tree";
import { SAMPLE_TRACE_ID } from "../mock/dataset";
import type { PlatformProfile, TraceResponseModel } from "../mock/model";

const props = withDefaults(defineProps<{ traceId?: string }>(), { traceId: "" });

const route = useRoute();
const router = useRouter();
const isMock = USE_MOCK;

const activeId = computed(() => (props.traceId || (route.params.traceId as string) || "").trim());
const queryInput = ref(activeId.value);
const trace = ref<TraceResponseModel | null>(null);
const expired = ref(false);
const notFound = ref(false);
const slowThresholds = ref<SlowThresholds>({ ...DEFAULT_SLOW_THRESHOLDS });
const collapsedKeys = ref<Set<string>>(new Set());

const focusMessageId = computed(() => {
  const fromQuery = typeof route.query.focus === "string" ? route.query.focus : null;
  return fromQuery || trace.value?.focusMessageId || null;
});

const rows = computed(() => traceTreeRows(trace.value?.roots ?? [], collapsedKeys.value));
const summary = computed(() => summarizeTrace(trace.value?.roots ?? [], slowThresholds.value));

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
  if (next.has(rowKey)) {
    next.delete(rowKey);
  } else {
    next.add(rowKey);
  }
  collapsedKeys.value = next;
}

function expandAll() {
  collapsedKeys.value = new Set();
}

function collapseServiceHops() {
  const next = new Set<string>();
  for (const row of traceTreeRows(trace.value?.roots ?? [])) {
    if (row.isServiceHop && row.hasChildren) {
      next.add(row.rowKey);
    }
  }
  collapsedKeys.value = next;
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
  expired.value = false;
  notFound.value = false;
  collapsedKeys.value = new Set();

  if (!activeId.value) {
    return;
  }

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
