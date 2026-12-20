<template>
  <section class="workspace-panel full-width-panel">
    <PageHeader title="Alerts" breadcrumb="告警规则">
      <router-link class="btn btn-primary" to="/alerts/new">+ 新建告警规则</router-link>
    </PageHeader>

    <div class="kpi-strip" role="region" aria-label="告警规则概览">
      <div class="kpi-cell">
        <span class="kpi-label">Total Rules</span>
        <span class="kpi-value">{{ rules.length }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Enabled</span>
        <span class="kpi-value is-success">{{ enabledCount }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Disabled</span>
        <span class="kpi-value">{{ rules.length - enabledCount }}</span>
      </div>
      <div class="kpi-cell">
        <span class="kpi-label">Invalid Target</span>
        <span class="kpi-value" :class="invalidCount > 0 ? 'is-danger' : ''">{{ invalidCount }}</span>
      </div>
    </div>

    <div class="table-toolbar">
      <div class="table-toolbar-group">
        <input
          v-model="q"
          class="field"
          type="search"
          placeholder="搜索规则名称或目标..."
          aria-label="搜索告警规则"
        />
        <select v-model="scopeFilter" class="select-field" aria-label="筛选作用范围">
          <option value="ALL">全部范围</option>
          <option value="SERVICE">服务告警</option>
          <option value="ORGANIZATION">组织告警</option>
        </select>
      </div>
      <span class="muted small">保存后默认关闭，需手动启用</span>
    </div>

    <p v-if="error" class="form-error" role="alert">{{ error }}</p>

    <div class="table-frame">
      <table class="data-table alerts-table">
        <colgroup>
          <col style="width: 24%" />
          <col style="width: 11%" />
          <col style="width: 20%" />
          <col style="width: 8%" />
          <col style="width: 9%" />
          <col style="width: 10%" />
          <col style="width: 18%" />
        </colgroup>
        <thead>
          <tr>
            <th>Rule Name</th>
            <th>Scope</th>
            <th>Target</th>
            <th class="num">Window</th>
            <th>Logic</th>
            <th>Status</th>
            <th style="text-align: right">Actions</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="rule in pagedRules" :key="rule.id">
            <td class="strong mono">
              <span>{{ rule.name }}</span>
              <span v-if="rule.invalid" class="status danger" style="margin-left: 6px">失效</span>
            </td>
            <td>{{ rule.scope === "SERVICE" ? "服务" : `组织 #${rule.orgId}` }}</td>
            <td class="mono muted">{{ formatTarget(rule) }}</td>
            <td class="num">{{ rule.windowPoints }}m</td>
            <td class="mono">{{ rule.combinator }}</td>
            <td>
              <span class="status" :class="rule.enabled ? 'success' : ''">{{ rule.enabled ? "已启用" : "已关闭" }}</span>
            </td>
            <td class="actions" style="flex-wrap: nowrap">
              <router-link class="btn btn-ghost btn-sm" :to="`/alerts/${rule.id}/edit`">编辑</router-link>
              <button
                v-if="!rule.enabled"
                class="btn btn-ghost btn-sm"
                type="button"
                :disabled="rule.invalid"
                @click="enable(rule.id)"
              >启用</button>
              <button v-else class="btn btn-ghost btn-sm" type="button" @click="disable(rule.id)">关闭</button>
              <button class="btn btn-ghost btn-sm" type="button" @click="deleteTarget = rule">删除</button>
            </td>
          </tr>
          <tr v-if="!pagedRules.length">
            <td colspan="7" class="empty">没有匹配的告警规则</td>
          </tr>
        </tbody>
      </table>

      <PaginationBar
        :total="filteredRules.length"
        :page="page"
        :page-size="pageSize"
        unit="条规则"
        @update:page="page = $event"
        @update:page-size="pageSize = $event"
      />
    </div>

    <ConfirmDialog
      :open="Boolean(deleteTarget)"
      title="删除告警规则"
      :message="`确定删除规则「${deleteTarget?.name ?? ''}」吗？`"
      confirm-text="确认删除"
      danger
      @confirm="confirmRemove"
      @cancel="deleteTarget = null"
    />
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api, ApiError } from "../api";
import type { AlertRule } from "../mock/model";
import PageHeader from "../components/PageHeader.vue";
import PaginationBar from "../components/PaginationBar.vue";
import ConfirmDialog from "../components/ConfirmDialog.vue";
import { useToast } from "../composables/useToast";

const route = useRoute();
const router = useRouter();
const toast = useToast();

const rules = ref<AlertRule[]>([]);
const q = ref("");
const scopeFilter = ref<"ALL" | "SERVICE" | "ORGANIZATION">("ALL");
const page = ref(1);
const pageSize = ref(10);
const error = ref("");
const deleteTarget = ref<AlertRule | null>(null);

const enabledCount = computed(() => rules.value.filter((r) => r.enabled).length);
const invalidCount = computed(() => rules.value.filter((r) => r.invalid).length);

const filteredRules = computed(() => {
  const kw = q.value.trim().toLowerCase();
  return rules.value.filter((rule) => {
    if (scopeFilter.value !== "ALL" && rule.scope !== scopeFilter.value) return false;
    if (!kw) return true;
    const hay = `${rule.name} ${formatTarget(rule)}`.toLowerCase();
    return hay.includes(kw);
  });
});

const pagedRules = computed(() => {
  const start = (page.value - 1) * pageSize.value;
  return filteredRules.value.slice(start, start + pageSize.value);
});

watch([q, scopeFilter], () => { page.value = 1; });

function formatTarget(rule: AlertRule): string {
  const t = rule.target;
  if (!t) return "—";
  return `${t.service} · ${t.type} ${t.name}`.trim();
}

async function load() {
  error.value = "";
  rules.value = await api<AlertRule[]>("/alerts");
}

async function enable(id: number) {
  error.value = "";
  try {
    await api(`/alerts/${id}/enable`, { method: "POST" });
    toast.success("规则已启用");
    await load();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "启用失败";
  }
}

async function disable(id: number) {
  error.value = "";
  try {
    await api(`/alerts/${id}/disable`, { method: "POST" });
    toast.success("规则已关闭");
    await load();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "关闭失败";
  }
}

async function confirmRemove() {
  if (!deleteTarget.value) return;
  const id = deleteTarget.value.id;
  deleteTarget.value = null;
  error.value = "";
  try {
    await api(`/alerts/${id}`, { method: "DELETE" });
    toast.success("规则已删除");
    await load();
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "删除失败";
  }
}

onMounted(() => {
  if (route.query.cardId) {
    void router.replace({ path: "/alerts/new", query: route.query });
    return;
  }
  void load();
});
</script>
