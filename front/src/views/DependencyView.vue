<template>
  <section class="workspace-panel service-report-panel">
    <PageHeader title="Dependency" :breadcrumb="`${service} / Dependency`">
      <TimeScope :initial-range="range" :bucket-seconds="bucketSeconds" @change="onRange" />
    </PageHeader>

    <div class="kpi-strip" role="region" aria-label="依赖汇总">
      <div class="kpi-cell">
        <span class="kpi-label">Downstream Peers</span>
        <span class="kpi-value">{{ downstream.length }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Upstream Peers</span>
        <span class="kpi-value">{{ upstream.length }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Outbound Calls</span>
        <span class="kpi-value">{{ outCalls.toLocaleString("zh-CN") }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Inbound Calls</span>
        <span class="kpi-value">{{ inCalls.toLocaleString("zh-CN") }}</span>
      </div>
    </div>

    <div class="problem-split">
      <div>
        <header class="panel-head" style="border-bottom-width: 1px; padding-bottom: var(--space-2)">
          <h3>下游（本服务调用）</h3>
          <span class="muted small mono">点击服务名跳转依赖</span>
        </header>
        <div class="table-frame">
          <table class="data-table">
            <thead>
              <tr>
                <th>Peer</th>
                <th class="num">Calls</th>
                <th class="num">Fail%</th>
                <th class="num">Avg</th>
                <th class="num">TP99</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="row in pagedDownstream"
                :key="row.peer"
                class="clickable-row"
                role="link"
                tabindex="0"
                @click="openPeer(row.peer)"
                @keydown.enter="openPeer(row.peer)"
              >
                <td class="mono strong">{{ row.peer }}</td>
                <td class="num">{{ row.calls }}</td>
                <td class="num" :class="row.failureRate > 0 ? 'num-danger' : 'num-zero'">{{ (row.failureRate * 100).toFixed(2) }}%</td>
                <td class="num">{{ row.avg.toFixed(1) }}</td>
                <td class="num">{{ row.tp99 }}</td>
              </tr>
              <tr v-if="!pagedDownstream.length">
                <td colspan="5" class="empty">当前范围内没有下游依赖</td>
              </tr>
            </tbody>
          </table>
          <PaginationBar
            :total="downstream.length"
            :page="downPage"
            :page-size="downPageSize"
            unit="个下游"
            @update:page="downPage = $event"
            @update:page-size="downPageSize = $event"
          />
        </div>
      </div>

      <div>
        <header class="panel-head" style="border-bottom-width: 1px; padding-bottom: var(--space-2)">
          <h3>上游（调用本服务）</h3>
          <span class="muted small mono">点击服务名跳转依赖</span>
        </header>
        <div class="table-frame">
          <table class="data-table">
            <thead>
              <tr>
                <th>Peer</th>
                <th class="num">Calls</th>
                <th class="num">Fail%</th>
                <th class="num">Avg</th>
                <th class="num">TP99</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="row in pagedUpstream"
                :key="row.peer"
                class="clickable-row"
                role="link"
                tabindex="0"
                @click="openPeer(row.peer)"
                @keydown.enter="openPeer(row.peer)"
              >
                <td class="mono strong">{{ row.peer }}</td>
                <td class="num">{{ row.calls }}</td>
                <td class="num" :class="row.failureRate > 0 ? 'num-danger' : 'num-zero'">{{ (row.failureRate * 100).toFixed(2) }}%</td>
                <td class="num">{{ row.avg.toFixed(1) }}</td>
                <td class="num">{{ row.tp99 }}</td>
              </tr>
              <tr v-if="!pagedUpstream.length">
                <td colspan="5" class="empty">当前范围内没有上游依赖</td>
              </tr>
            </tbody>
          </table>
          <PaginationBar
            :total="upstream.length"
            :page="upPage"
            :page-size="upPageSize"
            unit="个上游"
            @update:page="upPage = $event"
            @update:page-size="upPageSize = $event"
          />
        </div>
      </div>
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

const route = useRoute();
const router = useRouter();
const scope = useTimeScope();
const service = computed(() => route.params.service as string);

interface Row {
  peer: string;
  calls: number;
  failureRate: number;
  avg: number;
  tp99: number;
}

const downstream = ref<Row[]>([]);
const upstream = ref<Row[]>([]);
const range = scope.range;
const bucketSeconds = scope.bucketSeconds;
const downPage = ref(1);
const downPageSize = ref(10);
const upPage = ref(1);
const upPageSize = ref(10);

const outCalls = computed(() => downstream.value.reduce((s, r) => s + r.calls, 0));
const inCalls = computed(() => upstream.value.reduce((s, r) => s + r.calls, 0));

const pagedDownstream = computed(() => {
  const start = (downPage.value - 1) * downPageSize.value;
  return downstream.value.slice(start, start + downPageSize.value);
});

const pagedUpstream = computed(() => {
  const start = (upPage.value - 1) * upPageSize.value;
  return upstream.value.slice(start, start + upPageSize.value);
});

function onRange(payload: { range: string; bucketSeconds: number }) {
  scope.setScope(payload);
  void load();
}

async function openPeer(peer: string) {
  await router.push(`/svc/${encodeURIComponent(peer)}/dependency`);
}

async function load() {
  const [down, up] = await Promise.all([
    api<Row[]>("/reports/dependency/downstream", {
      query: { service: service.value, range: range.value },
    }),
    api<Row[]>("/reports/dependency/upstream", {
      query: { service: service.value, range: range.value },
    }),
  ]);
  downstream.value = down;
  upstream.value = up;
  downPage.value = 1;
  upPage.value = 1;
}

onMounted(load);
watch(service, load);
</script>
