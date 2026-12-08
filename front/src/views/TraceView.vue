<template>
  <section class="workspace-panel trace-panel">
    <header class="panel-head">
      <div class="panel-title-group">
        <h2>Trace</h2>
        <span v-if="summary.servicePath.length" class="panel-breadcrumb">
          {{ summary.servicePath.join(" → ") }}
        </span>
      </div>
      <div class="panel-head-tools">
        <span class="status mono">{{ messageId }}</span>
      </div>
    </header>

    <p v-if="expired" class="banner-danger">
      该原始树已超过 7 天留存期，汇总仍可查，但不可打开。
    </p>

    <template v-else>
      <div v-if="trace?.children?.length" class="trace-summary">
        <div class="trace-summary-metrics">
          <span class="trace-metric-item">
            <span>总耗时</span>
            <span class="trace-metric-value">{{ summary.totalDurationMs }} ms</span>
          </span>
          <span class="trace-metric-item">
            <span>服务层级</span>
            <span class="trace-metric-value">{{ summary.maxServiceDepth }} 层 · {{ summary.serviceCount }} 节点</span>
          </span>
          <span class="trace-metric-item">
            <span>SPAN 总数</span>
            <span class="trace-metric-value">{{ summary.spanCount }}</span>
          </span>
          <span class="trace-metric-item">
            <span>异常 / 缺失</span>
            <span class="trace-metric-value" :class="{ 'is-danger': summary.anomalyCount > 0 }">
              {{ summary.anomalyCount }}
            </span>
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
        已知父子关系但子树未收到时显示为缺失节点；曾收到但超期显示为过期节点。二者语义不同。耗时条按根 Span 总耗时等比对齐；<strong>同时超慢阈值且失败的指标以高对比红标着重高亮</strong>。
      </p>

      <div class="trace-frame">
        <div class="trace-ruler-head" aria-hidden="true">
          <span>调用层级 / 指标树</span>
          <span>类型</span>
          <span class="trace-col-dur">耗时 &amp; 占比</span>
          <span class="trace-ruler-ticks">
            <span v-for="tick in rulerTicks" :key="tick">{{ tick }}</span>
          </span>
          <span>状态 &amp; 详情</span>
        </div>

        <ul class="trace-tree">
          <TraceTreeNode
            v-for="child in trace?.children ?? []"
            :key="child.messageId"
            :node="child"
            :depth="0"
            :root-duration-ms="summary.totalDurationMs"
            :slow-thresholds="slowThresholds"
          />
        </ul>
      </div>
    </template>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { api, ApiError } from "../api";
import TraceTreeNode from "../components/TraceTreeNode.vue";
import {
  DEFAULT_SLOW_THRESHOLDS,
  summarizeTrace,
  type SlowThresholds,
} from "../domain/trace-spans";
import type { PlatformProfile, TraceNodeModel } from "../mock/model";

const props = defineProps<{ messageId: string }>();

const trace = ref<{ children: TraceNodeModel[] } | null>(null);
const expired = ref(false);
const slowThresholds = ref<SlowThresholds>({ ...DEFAULT_SLOW_THRESHOLDS });

const summary = computed(() => summarizeTrace(trace.value?.children ?? [], slowThresholds.value));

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

onMounted(async () => {
  try {
    const [loadedTrace, profile] = await Promise.all([
      api<{ children: TraceNodeModel[] }>(`/traces/${props.messageId}`),
      api<PlatformProfile>("/platform").catch(() => null),
    ]);
    trace.value = loadedTrace;
    if (profile?.slow) {
      slowThresholds.value = { ...profile.slow };
    }
  } catch (e) {
    // 超期：后端返回 TRACE_EXPIRED（410）
    if (e instanceof ApiError && e.status === 410) {
      expired.value = true;
    }
  }
});
</script>
