<template>
  <section class="workspace-panel service-report-panel">
    <PageHeader :title="`${title} · Type`" :breadcrumb="`${service} / ${title}`">
      <TimeScope :initial-range="range" :bucket-seconds="bucketSeconds" @change="onRange" />
    </PageHeader>

    <div class="kpi-strip" role="region" aria-label="汇总指标">
      <div class="kpi-cell">
        <span class="kpi-label">Types</span>
        <span class="kpi-value">{{ rows.length }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Total</span>
        <span class="kpi-value">{{ kpiTotal.toLocaleString("zh-CN") }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Fail / Fail%</span>
        <span class="kpi-value" :class="kpiFailures > 0 ? 'is-danger' : ''">{{ kpiFailures }} · {{ percent(kpiFailRate) }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Total QPS</span>
        <span class="kpi-value">{{ kpiQps.toFixed(2) }}</span>
      </div>
    </div>

    <div class="table-toolbar">
      <div class="table-toolbar-group">
        <input v-model="q" class="field" type="search" placeholder="筛选 Type..." aria-label="筛选 Type" />
      </div>
      <span class="muted small">{{ hint }}</span>
    </div>

    <div class="table-frame">
      <table class="data-table">
        <thead>
          <tr>
            <th><button class="sort-btn" :class="{ 'is-active': sortKey === 'type' }" type="button" @click="toggleSort('type')">Type {{ sortMark('type') }}</button></th>
            <th class="num"><button class="sort-btn" :class="{ 'is-active': sortKey === 'total' }" type="button" @click="toggleSort('total')">Total {{ sortMark('total') }}</button></th>
            <th class="num"><button class="sort-btn" :class="{ 'is-active': sortKey === 'failures' }" type="button" @click="toggleSort('failures')">Fail {{ sortMark('failures') }}</button></th>
            <th class="num"><button class="sort-btn" :class="{ 'is-active': sortKey === 'failureRate' }" type="button" @click="toggleSort('failureRate')">Fail% {{ sortMark('failureRate') }}</button></th>
            <template v-if="showsDuration">
              <th class="num">Min</th>
              <th class="num">Max</th>
              <th class="num"><button class="sort-btn" :class="{ 'is-active': sortKey === 'avg' }" type="button" @click="toggleSort('avg')">Avg {{ sortMark('avg') }}</button></th>
              <th class="num">TP90</th>
              <th class="num">TP95</th>
              <th class="num"><button class="sort-btn" :class="{ 'is-active': sortKey === 'tp99' }" type="button" @click="toggleSort('tp99')">TP99 {{ sortMark('tp99') }}</button></th>
              <th class="num">TP999</th>
            </template>
            <th class="num"><button class="sort-btn" :class="{ 'is-active': sortKey === 'qps' }" type="button" @click="toggleSort('qps')">QPS {{ sortMark('qps') }}</button></th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="row in paged"
            :key="row.type"
            class="clickable-row"
            role="link"
            tabindex="0"
            :aria-label="`查看 ${row.type}`"
            @click="open(row.type)"
            @keydown.enter="open(row.type)"
          >
            <td class="strong mono">{{ row.type }}</td>
            <td class="num">{{ row.total }}</td>
            <td class="num" :class="row.failures > 0 ? 'num-danger' : 'num-zero'">{{ row.failures }}</td>
            <td class="num" :class="row.failureRate > 0 ? 'num-danger' : 'num-zero'">{{ percent(row.failureRate) }}</td>
            <template v-if="showsDuration">
              <td class="num" :class="row.min === 0 ? 'num-zero' : ''">{{ row.min ?? "—" }}</td>
              <td class="num">{{ row.max ?? "—" }}</td>
              <td class="num">{{ row.avg ?? "—" }}</td>
              <td class="num">{{ row.tp90 ?? "—" }}</td>
              <td class="num">{{ row.tp95 ?? "—" }}</td>
              <td class="num">{{ row.tp99 ?? "—" }}</td>
              <td class="num">{{ row.tp999 ?? "—" }}</td>
            </template>
            <td class="num">{{ row.qps?.toFixed(2) ?? "—" }}</td>
          </tr>
          <tr v-if="!paged.length">
            <td :colspan="showsDuration ? 12 : 5" class="empty">当前范围内没有数据</td>
          </tr>
        </tbody>
      </table>

      <PaginationBar
        :total="sorted.length"
        :page="page"
        :page-size="pageSize"
        @update:page="page = $event"
        @update:page-size="pageSize = $event"
      />
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api } from "../api";
import TimeScope from "../components/TimeScope.vue";
import PageHeader from "../components/PageHeader.vue";
import PaginationBar from "../components/PaginationBar.vue";
import { useTimeScope } from "../composables/useTimeScope";

const props = defineProps<{ kind: "TRANSACTION" | "EVENT" }>();
const route = useRoute();
const router = useRouter();
const scope = useTimeScope();

interface Row {
  type: string;
  total: number;
  failures: number;
  failureRate: number;
  min?: number;
  max?: number;
  avg?: number;
  tp90?: number | null;
  tp95?: number | null;
  tp99?: number | null;
  tp999?: number | null;
  qps: number;
}

type SortKey = "type" | "total" | "failures" | "failureRate" | "avg" | "tp99" | "qps";

const rows = ref<Row[]>([]);
const bucketSeconds = scope.bucketSeconds;
const range = scope.range;
const q = ref("");
const sortKey = ref<SortKey>("total");
const sortDir = ref<"asc" | "desc">("desc");
const page = ref(1);
const pageSize = ref(20);

const service = computed(() => route.params.service as string);
const title = computed(() => (props.kind === "TRANSACTION" ? "Transaction" : "Event"));
const showsDuration = computed(() => props.kind === "TRANSACTION");
const hint = computed(() =>
  props.kind === "TRANSACTION"
    ? "点击 Type 进入 Name 列表（不直接进入趋势）"
    : "Event 仅提供次数类指标与 QPS"
);

const kpiTotal = computed(() => rows.value.reduce((sum, r) => sum + (r.total ?? 0), 0));
const kpiFailures = computed(() => rows.value.reduce((sum, r) => sum + (r.failures ?? 0), 0));
const kpiFailRate = computed(() => (kpiTotal.value > 0 ? kpiFailures.value / kpiTotal.value : 0));
const kpiQps = computed(() => rows.value.reduce((sum, r) => sum + (r.qps ?? 0), 0));

const sorted = computed(() => {
  const kw = q.value.trim().toLowerCase();
  const base = kw ? rows.value.filter((r) => r.type.toLowerCase().includes(kw)) : [...rows.value];
  const factor = sortDir.value === "asc" ? 1 : -1;
  return base.sort((a, b) => {
    const av = a[sortKey.value] ?? -1;
    const bv = b[sortKey.value] ?? -1;
    if (typeof av === "string" && typeof bv === "string") return av.localeCompare(bv) * factor;
    return (Number(av) - Number(bv)) * factor;
  });
});

const paged = computed(() => {
  const start = (page.value - 1) * pageSize.value;
  return sorted.value.slice(start, start + pageSize.value);
});

watch(q, () => { page.value = 1; });

function toggleSort(key: SortKey) {
  if (sortKey.value === key) sortDir.value = sortDir.value === "desc" ? "asc" : "desc";
  else { sortKey.value = key; sortDir.value = key === "type" ? "asc" : "desc"; }
}

function sortMark(key: SortKey) {
  if (sortKey.value !== key) return "";
  return sortDir.value === "asc" ? "↑" : "↓";
}

function percent(value: number | null): string {
  return value === null || value === undefined ? "—" : `${(value * 100).toFixed(2)}%`;
}

function onRange(payload: { range: string; bucketSeconds: number }) {
  scope.setScope(payload);
  void load();
}

async function load() {
  const path = props.kind === "TRANSACTION" ? "/reports/transaction/types" : "/reports/event/types";
  rows.value = await api<Row[]>(path, { query: { service: service.value, range: range.value } });
}

async function open(type: string) {
  const segment = props.kind === "TRANSACTION" ? "transaction" : "event";
  await router.push(`/svc/${service.value}/${segment}/${encodeURIComponent(type)}`);
}

onMounted(load);
watch(() => [route.params.service, props.kind], load);
</script>
