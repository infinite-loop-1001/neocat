<template>
  <section class="workspace-panel">
    <PageHeader title="Services" breadcrumb="服务目录">
      <span class="status">{{ services.length }} 个服务</span>
    </PageHeader>

    <div class="kpi-strip" role="region" aria-label="服务概览指标">
      <div class="kpi-cell">
        <span class="kpi-label">Services</span>
        <span class="kpi-value">{{ services.length }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Total Instances</span>
        <span class="kpi-value">{{ totalInstances }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Filtered</span>
        <span class="kpi-value">{{ filtered.length }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Active Reporting</span>
        <span class="kpi-value is-success">{{ activeServices }}</span>
      </div>
    </div>

    <div class="table-toolbar">
      <div class="table-toolbar-group">
        <input
          v-model="q"
          class="field"
          type="search"
          placeholder="模糊筛选服务名（如 ord / gw / py）..."
          aria-label="筛选服务"
        />
      </div>
      <span class="muted small mono">点击行直接进入 Transaction 报表</span>
    </div>

    <div class="table-frame">
      <table class="data-table">
        <thead>
          <tr>
            <th>Service</th>
            <th class="num" style="width: 140px">Instances</th>
            <th style="width: 300px; text-align: right">Quick Domains</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="s in paged"
            :key="s.name"
            class="clickable-row"
            role="link"
            tabindex="0"
            :aria-label="`查看 ${s.name} 报表`"
            @click="open(s.name)"
            @keydown.enter="open(s.name)"
          >
            <td class="strong mono">{{ s.name }}</td>
            <td class="num">
              <span class="strong">{{ s.instances.length }}</span>
              <span class="muted small"> 台</span>
            </td>
            <td class="actions">
              <button class="btn btn-ghost btn-sm" type="button" @click.stop="openDomain(s.name, 'transaction')">Transaction</button>
              <button class="btn btn-ghost btn-sm" type="button" @click.stop="openDomain(s.name, 'problem')">Problem</button>
              <button class="btn btn-ghost btn-sm" type="button" @click.stop="openDomain(s.name, 'heartbeat')">Heartbeat</button>
            </td>
          </tr>
          <tr v-if="!paged.length">
            <td colspan="3" class="empty">当前范围内没有匹配的服务</td>
          </tr>
        </tbody>
      </table>

      <PaginationBar
        :total="filtered.length"
        :page="page"
        :page-size="pageSize"
        unit="个服务"
        @update:page="page = $event"
        @update:page-size="pageSize = $event"
      />
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRouter } from "vue-router";
import { api } from "../api";
import { filterServicesFuzzy } from "../domain/service-search";
import PageHeader from "../components/PageHeader.vue";
import PaginationBar from "../components/PaginationBar.vue";

interface ServiceRow {
  name: string;
  instances: string[];
}

const router = useRouter();
const services = ref<ServiceRow[]>([]);
const q = ref("");
const page = ref(1);
const pageSize = ref(10);

const totalInstances = computed(() =>
  services.value.reduce((sum, item) => sum + item.instances.length, 0),
);
const activeServices = computed(() =>
  services.value.filter((item) => item.instances.length > 0).length,
);

const filtered = computed(() => filterServicesFuzzy(services.value, q.value));
const paged = computed(() => {
  const start = (page.value - 1) * pageSize.value;
  return filtered.value.slice(start, start + pageSize.value);
});

watch(q, () => {
  page.value = 1;
});

async function open(name: string) {
  await router.push(`/svc/${encodeURIComponent(name)}/transaction`);
}

async function openDomain(name: string, domain: string) {
  await router.push(`/svc/${encodeURIComponent(name)}/${domain}`);
}

onMounted(async () => {
  services.value = await api<ServiceRow[]>("/services");
});
</script>
