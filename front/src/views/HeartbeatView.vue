<template>
  <section class="workspace-panel service-report-panel">
    <PageHeader title="Heartbeat" :breadcrumb="`${service} / Heartbeat (JVM)`">
      <TimeScope :initial-range="range" :bucket-seconds="bucketSeconds" @change="onRange" />
    </PageHeader>

    <div class="table-toolbar">
      <div class="table-toolbar-group">
        <label class="field-label" for="hb-category" style="margin: 0">指标分类</label>
        <select id="hb-category" v-model="selectedCategory" class="select-field" style="min-width: 180px">
          <option value="ALL">全部 JVM 指标（{{ totalMetricCount }}）</option>
          <option value="MEMORY">内存信息（Memory）</option>
          <option v-for="group in otherGroups" :key="group.key" :value="group.key">{{ group.label }}</option>
        </select>

        <MachinePicker
          v-model="selectedInstances"
          :machines="machines"
          :page-size="6"
          hint="勾选后只展示选中的 JVM 实例；不同实例的值不会被相加。"
        />
      </div>

      <span class="muted small">按实例独立展示 · 缺口以断线表示</span>
    </div>

    <section v-if="showMemory" class="heartbeat-group">
      <h3 class="heartbeat-group-title">内存信息</h3>
      <section
        v-for="group in memoryGroups"
        :key="group.key"
        class="heartbeat-partition"
      >
        <template v-if="visibleMetrics(group.metrics).length">
          <h4 class="heartbeat-partition-title">{{ group.label }}</h4>
          <div class="mini-chart-grid">
            <MiniChart
              v-for="item in visibleMetrics(group.metrics)"
              :key="item.metric"
              :title="item.name"
              :unit="item.unit"
              :note="item.note"
              :empty-text="item.emptyNote"
              :series="seriesFor(item.metric)"
            />
          </div>
        </template>
      </section>
    </section>

    <section
      v-for="group in otherGroups"
      v-show="showOtherGroup(group.key)"
      :key="group.key"
      class="heartbeat-group"
    >
      <template v-if="visibleMetrics(group.metrics).length">
        <h3 class="heartbeat-group-title">{{ group.label }}</h3>
        <div class="mini-chart-grid">
          <MiniChart
            v-for="item in visibleMetrics(group.metrics)"
            :key="item.metric"
            :title="item.name"
            :unit="item.unit"
            :note="item.note"
            :series="seriesFor(item.metric)"
          />
        </div>
      </template>
    </section>

    <div class="table-frame" style="border-top: 0">
      <PaginationBar
        :total="filteredMetricKeys.length"
        :page="page"
        :page-size="pageSize"
        :page-sizes="[6, 12, 24]"
        unit="项指标"
        aria-label="指标卡片分页"
        @update:page="page = $event"
        @update:page-size="pageSize = $event"
      />
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { api } from "../api";
import type { Point } from "../api/types";
import { HEARTBEAT_GROUPS } from "../api/heartbeat";
import { seriesColor } from "../api/palette";
import MachinePicker, { type MachineOption } from "../components/MachinePicker.vue";
import MiniChart from "../components/MiniChart.vue";
import TimeScope from "../components/TimeScope.vue";
import PageHeader from "../components/PageHeader.vue";
import PaginationBar from "../components/PaginationBar.vue";
import { currentHourScope } from "../api/time-range";

const route = useRoute();
const service = computed(() => route.params.service as string);

interface SeriesResponse {
  series: { instance: string; points: Point[] }[];
}

const range = ref(currentHourScope().range);
const bucketSeconds = ref(600);
const machines = ref<MachineOption[]>([]);
const selectedInstances = ref<string[]>([]);
const selectedCategory = ref("ALL");
const page = ref(1);
const pageSize = ref(12);
const byMetric = ref<Record<string, { instance: string; points: Point[] }[]>>({});

const order = computed(() => machines.value.map((m) => m.instance));
const memoryGroups = computed(() => HEARTBEAT_GROUPS.filter((g) => g.kind === "memory"));
const otherGroups = computed(() => HEARTBEAT_GROUPS.filter((g) => g.kind !== "memory"));
const totalMetricCount = computed(() => HEARTBEAT_GROUPS.reduce((sum, g) => sum + g.metrics.length, 0));

const showMemory = computed(() => selectedCategory.value === "ALL" || selectedCategory.value === "MEMORY");
function showOtherGroup(key: string) {
  return selectedCategory.value === "ALL" || selectedCategory.value === key;
}

const filteredMetricKeys = computed(() => {
  const keys: string[] = [];
  if (showMemory.value) {
    for (const group of memoryGroups.value) {
      for (const m of group.metrics) keys.push(m.metric);
    }
  }
  for (const group of otherGroups.value) {
    if (!showOtherGroup(group.key)) continue;
    for (const m of group.metrics) keys.push(m.metric);
  }
  return keys;
});

const pagedMetricKeySet = computed(() => {
  const start = (page.value - 1) * pageSize.value;
  return new Set(filteredMetricKeys.value.slice(start, start + pageSize.value));
});

function visibleMetrics<T extends { metric: string }>(metrics: T[]): T[] {
  return metrics.filter((m) => pagedMetricKeySet.value.has(m.metric));
}

watch(selectedCategory, () => {
  page.value = 1;
});

function seriesFor(metric: string) {
  return (byMetric.value[metric] ?? []).map((s) => ({
    name: s.instance,
    points: s.points,
    color: seriesColor(Math.max(0, order.value.indexOf(s.instance))),
  }));
}

function onRange(payload: { range: string; bucketSeconds: number }) {
  range.value = payload.range;
  bucketSeconds.value = payload.bucketSeconds;
  void load();
}

async function load() {
  const instances = await api<{ instance: string; value: number }[]>("/reports/heartbeat/instances", {
    query: { service: service.value, metric: "heap-used", range: range.value },
  });
  machines.value = instances.map((row) => ({ instance: row.instance }));

  const metrics = HEARTBEAT_GROUPS.flatMap((g) => g.metrics.map((m) => m.metric));
  const responses = await Promise.all(
    metrics.map((metric) =>
      api<SeriesResponse>("/reports/heartbeat/series", {
        query: {
          service: service.value,
          metric,
          range: range.value,
          instances: selectedInstances.value.join(",") || undefined,
        },
      })
    )
  );
  byMetric.value = Object.fromEntries(
    metrics.map((metric, index) => [metric, responses[index].series ?? []])
  );
}

onMounted(load);
watch(service, load);
watch(selectedInstances, load);
</script>
