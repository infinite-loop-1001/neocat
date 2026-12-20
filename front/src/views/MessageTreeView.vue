<template>
  <section class="workspace-panel trace-panel">
    <PageHeader title="MessageTree" :breadcrumb="tree ? `${tree.service}${tree.instance ? ` · ${tree.instance}` : ''}` : messageId">
      <router-link
        v-if="tree?.parentMessageId"
        class="btn btn-ghost btn-sm"
        :to="`/message-trees/${encodeURIComponent(tree.parentMessageId)}`"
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
    </PageHeader>

    <p v-if="expired" class="banner-danger">
      该原始 MessageTree 已超过 7 天留存期，汇总仍可查，但不可打开。
    </p>
    <p v-else-if="notFound" class="banner-warn">
      未找到对应的 MessageTree（{{ messageId }}）。
    </p>

    <template v-else-if="tree">
      <div class="trace-meta-chips">
        <span class="meta-chip">
          <span>Message ID:</span>
          <strong>{{ messageId }}</strong>
          <button class="meta-chip-copy" type="button" @click="copyText(messageId, 'Message ID')">复制</button>
        </span>
        <span v-if="tree.traceId" class="meta-chip">
          <span>Root Trace ID:</span>
          <strong>{{ tree.traceId }}</strong>
          <button class="meta-chip-copy" type="button" @click="copyText(tree.traceId, 'Trace ID')">复制</button>
        </span>
        <span class="meta-chip">
          <span>Service:</span>
          <strong>{{ tree.service }}</strong>
        </span>
        <span v-if="tree.instance" class="meta-chip">
          <span>Instance:</span>
          <strong>{{ tree.instance }}</strong>
        </span>
        <span class="meta-chip">
          <span>Duration:</span>
          <strong>{{ summary.totalDurationMs }} ms</strong>
        </span>
        <span class="meta-chip">
          <span>Nodes:</span>
          <strong>{{ summary.nodeCount }}</strong>
        </span>
        <span v-if="summary.anomalyCount > 0" class="status critical">
          异常 {{ summary.anomalyCount }}
        </span>
      </div>

      <div class="table-toolbar">
        <div class="table-toolbar-group">
          <input
            v-model="nodeSearch"
            class="field"
            type="search"
            placeholder="搜索节点名、SQL 或异常..."
            aria-label="搜索节点"
          />
          <div class="preset-group" role="group" aria-label="状态筛选">
            <button class="preset-btn" :class="{ 'is-active': modeFilter === 'ALL' }" type="button" @click="modeFilter = 'ALL'">All</button>
            <button class="preset-btn" :class="{ 'is-active': modeFilter === 'SLOW' }" type="button" @click="modeFilter = 'SLOW'">Slow</button>
            <button class="preset-btn" :class="{ 'is-active': modeFilter === 'ERROR' }" type="button" @click="modeFilter = 'ERROR'">Errors</button>
          </div>
        </div>
        <div class="table-toolbar-group">
          <button class="btn btn-ghost btn-sm" type="button" @click="expandAll">Expand All</button>
          <button class="btn btn-ghost btn-sm" type="button" @click="collapseAll">Collapse All</button>
        </div>
      </div>

      <div class="trace-frame">
        <div class="trace-ruler-head" aria-hidden="true">
          <span>Component / Call Tree</span>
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
          :cross-service="false"
          selectable
          :selected-row-key="selectedRow?.rowKey ?? null"
          @toggle="toggleCollapse"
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
            <span class="trace-kv-label">Status</span>
            <span class="trace-kv-value" :class="selectedSeverity === 'critical' || selectedSeverity === 'error' ? 'is-danger' : ''">
              {{ selectedRow.node.status === '0' ? 'OK' : `ERROR (${selectedRow.node.status})` }}
            </span>
          </div>
          <div class="trace-kv-item">
            <span class="trace-kv-label">Start Offset</span>
            <span class="trace-kv-value">+{{ selectedRow.relOffsetMs ?? 0 }} ms</span>
          </div>
          <div class="trace-kv-item">
            <span class="trace-kv-label">Duration</span>
            <span class="trace-kv-value">{{ selectedRow.node.kind === 'EVENT' ? '—' : `${selectedRow.node.durationMs} ms` }}</span>
          </div>
          <div class="trace-kv-item">
            <span class="trace-kv-label">Service / Instance</span>
            <span class="trace-kv-value">{{ selectedRow.node.service }} · {{ selectedRow.node.instance || '—' }}</span>
          </div>
        </div>

        <div class="form-field">
          <span class="field-label">Node Name</span>
          <pre class="trace-code-block">{{ selectedRow.node.name }}</pre>
        </div>

        <div v-if="selectedRow.node.detail || selectedRow.node.reason" class="form-field">
          <div style="display: flex; align-items: center; justify-content: space-between; gap: 8px">
            <span class="field-label">Detail / Statement / Stack</span>
            <button
              class="btn btn-ghost btn-sm"
              type="button"
              @click="copyText(selectedRow.node.detail || selectedRow.node.reason || '', '节点详情')"
            >复制</button>
          </div>
          <pre class="trace-code-block">{{ selectedRow.node.detail || selectedRow.node.reason }}</pre>
        </div>
      </template>

      <template #footer>
        <button class="btn btn-ghost" type="button" @click="selectedRow = null">关闭</button>
      </template>
    </SlideDrawer>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { api, ApiError } from "../api";
import MessageNodeTable from "../components/MessageNodeTable.vue";
import PageHeader from "../components/PageHeader.vue";
import SlideDrawer from "../components/SlideDrawer.vue";
import { useToast } from "../composables/useToast";
import {
  classifyNodeSeverity,
  DEFAULT_SLOW_THRESHOLDS,
  messageTreeRows,
  summarizeMessageTree,
  type SlowThresholds,
  type TreeTableRow,
} from "../domain/message-tree";
import type { MessageTreeModel, PlatformProfile } from "../mock/model";

const props = defineProps<{ messageId: string }>();
const toast = useToast();

const tree = ref<MessageTreeModel | null>(null);
const expired = ref(false);
const notFound = ref(false);
const slowThresholds = ref<SlowThresholds>({ ...DEFAULT_SLOW_THRESHOLDS });
const collapsedKeys = ref<Set<string>>(new Set());
const nodeSearch = ref("");
const modeFilter = ref<"ALL" | "SLOW" | "ERROR">("ALL");
const selectedRow = ref<TreeTableRow | null>(null);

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

const filteredRows = computed(() => {
  const kw = nodeSearch.value.trim().toLowerCase();
  return rows.value.filter((row) => {
    if (kw) {
      const hay = `${row.node.name} ${row.node.category} ${row.node.detail ?? ""} ${row.node.reason ?? ""}`.toLowerCase();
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

const selectedSeverity = computed(() =>
  selectedRow.value
    ? classifyNodeSeverity(selectedRow.value.node, selectedRow.value.depth, summary.value.totalDurationMs, slowThresholds.value)
    : "normal",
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
  if (next.has(rowKey)) next.delete(rowKey);
  else next.add(rowKey);
  collapsedKeys.value = next;
}

function expandAll() {
  collapsedKeys.value = new Set();
}

function collapseAll() {
  const next = new Set<string>();
  for (const row of rows.value) {
    if (row.depth > 0 && row.hasChildren) next.add(row.rowKey);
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

async function load() {
  tree.value = null;
  selectedRow.value = null;
  expired.value = false;
  notFound.value = false;
  collapsedKeys.value = new Set();
  nodeSearch.value = "";
  modeFilter.value = "ALL";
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
