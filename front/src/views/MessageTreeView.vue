<template>
  <section class="workspace-panel trace-panel">
    <header class="panel-head">
      <div class="panel-title-group">
        <h2>MessageTree</h2>
        <span v-if="tree" class="panel-breadcrumb">
          <span class="mono strong">{{ tree.service }}</span>
          <span v-if="tree.instance" class="mono muted"> · {{ tree.instance }}</span>
        </span>
      </div>
      <div class="panel-head-tools">
        <span class="status mono" :title="`MessageTree ID: ${messageId}`">{{ messageId }}</span>
        <router-link
          v-if="tree?.parentMessageId"
          class="btn btn-ghost btn-sm"
          :to="`/message-trees/${encodeURIComponent(tree.parentMessageId)}`"
          :title="`跳转至上游来源 MessageTree: ${tree.parentMessageId}`"
        >
          ← 上游 MessageTree
        </router-link>
        <router-link
          v-if="tree?.traceId"
          class="btn btn-primary btn-sm"
          :to="`/trace/${encodeURIComponent(tree.traceId)}?focus=${encodeURIComponent(tree.messageId)}`"
        >
          查看完整跨服务 Trace →
        </router-link>
      </div>
    </header>

    <p v-if="expired" class="banner-danger">
      该原始 MessageTree 已超过 7 天留存期，汇总仍可查，但不可打开。
    </p>
    <p v-else-if="notFound" class="banner-warn">
      未找到对应的 MessageTree（{{ messageId }}）。
    </p>

    <template v-else-if="tree">
      <div class="trace-summary">
        <div class="trace-summary-metrics">
          <span class="trace-metric-item">
            <span>所属服务</span>
            <span class="trace-metric-value">{{ tree.service }}</span>
          </span>
          <span class="trace-metric-item">
            <span>总耗时</span>
            <span class="trace-metric-value">{{ summary.totalDurationMs }} ms</span>
          </span>
          <span class="trace-metric-item">
            <span>节点总数</span>
            <span class="trace-metric-value">{{ summary.nodeCount }}</span>
          </span>
          <span class="trace-metric-item">
            <span>异常节点</span>
            <span class="trace-metric-value" :class="{ 'is-danger': summary.anomalyCount > 0 }">
              {{ summary.anomalyCount }}
            </span>
          </span>
          <span v-if="tree.traceId" class="trace-metric-item">
            <span>Trace ID</span>
            <span class="trace-metric-value">{{ tree.traceId }}</span>
          </span>
          <span v-if="tree.parentMessageId" class="trace-metric-item">
            <span>来源 MessageTree</span>
            <router-link
              class="trace-metric-value mono"
              :to="`/message-trees/${encodeURIComponent(tree.parentMessageId)}`"
            >
              {{ tree.parentMessageId }}
            </router-link>
          </span>
        </div>

        <span
          v-if="summary.bottleneck"
          class="trace-bottleneck-pill"
          :title="`${summary.bottleneck.service} · ${summary.bottleneck.name} (${summary.bottleneck.durationMs} ms)`"
        >
          关键瓶颈 · 慢 + 异常：{{ summary.bottleneck.name }} ({{ summary.bottleneck.durationMs }} ms · {{ summary.bottleneck.pct.toFixed(1) }}%)
        </span>
      </div>

      <p class="hint">
        当前仅展示 <strong>{{ tree.service }}</strong> 单次请求上下文内的独立 MessageTree（不展开其他服务）。如需追踪上下游完整调用链，请点击右上角「查看完整跨服务 Trace」。
      </p>

      <div class="trace-frame">
        <div class="trace-ruler-head" aria-hidden="true">
          <span>本地调用层级 / 消息节点</span>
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
          :cross-service="false"
          @toggle="toggleCollapse"
        />
      </div>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { api, ApiError } from "../api";
import MessageNodeTable from "../components/MessageNodeTable.vue";
import {
  DEFAULT_SLOW_THRESHOLDS,
  messageTreeRows,
  summarizeMessageTree,
  type SlowThresholds,
} from "../domain/message-tree";
import type { MessageTreeModel, PlatformProfile } from "../mock/model";

const props = defineProps<{ messageId: string }>();

const tree = ref<MessageTreeModel | null>(null);
const expired = ref(false);
const notFound = ref(false);
const slowThresholds = ref<SlowThresholds>({ ...DEFAULT_SLOW_THRESHOLDS });
const collapsedKeys = ref<Set<string>>(new Set());

const rows = computed(() =>
  tree.value
    ? messageTreeRows(tree.value.nodes, {
        service: tree.value.service,
        instance: tree.value.instance,
        messageId: tree.value.messageId,
        collapsedKeys: collapsedKeys.value,
      })
    : [],
);

const summary = computed(() =>
  summarizeMessageTree(tree.value?.nodes ?? [], tree.value?.service ?? "", slowThresholds.value),
);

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

async function load() {
  tree.value = null;
  expired.value = false;
  notFound.value = false;
  collapsedKeys.value = new Set();
  try {
    const [loadedTree, profile] = await Promise.all([
      api<MessageTreeModel>(`/message-trees/${encodeURIComponent(props.messageId)}`),
      api<PlatformProfile>("/platform").catch(() => null),
    ]);
    tree.value = loadedTree;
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
watch(() => props.messageId, load);
</script>
