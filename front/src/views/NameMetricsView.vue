<template>
  <section class="workspace-panel service-report-panel">
    <PageHeader :title="`${kind === 'TRANSACTION' ? 'Transaction' : 'Event'} · ${type}`" :breadcrumb="`${service} / ${kind === 'TRANSACTION' ? 'Transaction' : 'Event'} / ${type}`">
      <TimeScope :initial-range="range" :bucket-seconds="bucketSeconds" @change="onRange" />
      <router-link class="btn btn-ghost" :to="`/svc/${service}/${segment}`">← 返回 Type</router-link>
    </PageHeader>

    <div class="kpi-strip" role="region" aria-label="Name 汇总指标">
      <div class="kpi-cell">
        <span class="kpi-label">Names</span>
        <span class="kpi-value">{{ rows.length }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Total</span>
        <span class="kpi-value">{{ kpiTotal.toLocaleString("zh-CN") }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Fail</span>
        <span class="kpi-value" :class="kpiFailures > 0 ? 'is-danger' : ''">{{ kpiFailures }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Total QPS</span>
        <span class="kpi-value">{{ kpiQps.toFixed(2) }}</span>
      </div>
    </div>

    <div class="table-toolbar">
      <div class="table-toolbar-group">
        <input v-model="q" class="field" type="search" placeholder="筛选 Name..." aria-label="筛选 Name" />
      </div>
      <span class="muted small">{{ hint }}</span>
    </div>

    <div class="table-frame">
      <table class="data-table">
        <thead>
          <tr>
            <th><button class="sort-btn" :class="{ 'is-active': sortKey === 'name' }" type="button" @click="toggleSort('name')">Name {{ sortMark('name') }}</button></th>
            <th class="num"><button class="sort-btn" :class="{ 'is-active': sortKey === 'total' }" type="button" @click="toggleSort('total')">Total {{ sortMark('total') }}</button></th>
            <th class="num"><button class="sort-btn" :class="{ 'is-active': sortKey === 'failures' }" type="button" @click="toggleSort('failures')">Fail {{ sortMark('failures') }}</button></th>
            <template v-if="showsDuration">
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
            :key="row.name"
            class="clickable-row"
            role="link"
            tabindex="0"
            :aria-label="`查看 ${row.name} 趋势`"
            @click="open(row.name)"
            @keydown.enter="open(row.name)"
          >
            <td class="strong mono">{{ row.name }}</td>
            <td class="num">{{ row.total }}</td>
            <td class="num" :class="row.failures > 0 ? 'num-danger' : 'num-zero'">{{ row.failures }}</td>
            <template v-if="showsDuration">
              <td class="num">{{ row.avg ?? "—" }}</td>
              <td class="num">{{ row.tp90 ?? "—" }}</td>
              <td class="num">{{ row.tp95 ?? "—" }}</td>
              <td class="num">{{ row.tp99 ?? "—" }}</td>
              <td class="num">{{ row.tp999 ?? "—" }}</td>
            </template>
            <td class="num">{{ row.qps?.toFixed(2) ?? "—" }}</td>
          </tr>
          <tr v-if="!paged.length">
            <td :colspan="showsDuration ? 9 : 4" class="empty">该 Type 在当前范围内没有数据</td>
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
  name: string;
  total: number;
  failures: number;
  avg: number;
  tp90: number | null;
  tp95: number | null;
  tp99: number | null;
  tp999: number | null;
  qps: number;
}

type SortKey = "name" | "total" | "failures" | "avg" | "tp99" | "qps";

const rows = ref<Row[]>([]);
const range = scope.range;
const bucketSeconds = scope.bucketSeconds;
const q = ref("");
const sortKey = ref<SortKey>("total");
const sortDir = ref<"asc" | "desc">("desc");
const page = ref(1);
const pageSize = ref(20);

const service = computed(() => route.params.service as string);
const type = computed(() => route.params.type as string);
const segment = computed(() => (props.kind === "TRANSACTION" ? "transaction" : "event"));
const showsDuration = computed(() => props.kind === "TRANSACTION");
const hint = computed(() =>
  props.kind === "TRANSACTION"
    ? "点击 Name 进入趋势详情（默认全部聚合与 Hits）"
    : "点击 Name 查看 Hits/QPS 趋势"
);

const kpiTotal = computed(() => rows.value.reduce((sum, r) => sum + (r.total ?? 0), 0));
const kpiFailures = computed(() => rows.value.reduce((sum, r) => sum + (r.failures ?? 0), 0));
const kpiQps = computed(() => rows.value.reduce((sum, r) => sum + (r.qps ?? 0), 0));

const sorted = computed(() => {
  const kw = q.value.trim().toLowerCase();
  const base = kw ? rows.value.filter((r) => r.name.toLowerCase().includes(kw)) : [...rows.value];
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
  else { sortKey.value = key; sortDir.value = key === "name" ? "asc" : "desc"; }
}

function sortMark(key: SortKey) {
  if (sortKey.value !== key) return "";
  return sortDir.value === "asc" ? "↑" : "↓";
}

function onRange(payload: { range: string; bucketSeconds: number }) {
  scope.setScope(payload);
  void load();
}

async function load() {
  const path = props.kind === "TRANSACTION" ? "/reports/transaction/names" : "/reports/event/names";
  rows.value = await api<Row[]>(path, {
    query: { service: service.value, type: type.value, range: range.value },
  });
}

async function open(name: string) {
  await router.push(`/svc/${service.value}/${segment.value}/${encodeURIComponent(type.value)}/${encodeURIComponent(name)}`);
}

onMounted(load);
watch(() => [route.params.service, route.params.type, props.kind], load);
</script>
