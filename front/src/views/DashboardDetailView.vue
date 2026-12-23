<template>
  <section class="workspace-panel full-width-panel">
    <PageHeader :title="board?.name ?? '大盘'" :breadcrumb="`Dashboards / ${board?.name ?? `#${dashboardId}`}`">
      <TimeScope :initial-range="range" :bucket-seconds="bucketSeconds" @change="onRange" />
      <button class="btn btn-primary" type="button" @click="openCreateDrawer">+ 添加卡片</button>
      <router-link class="btn btn-ghost" to="/dashboards">← 返回大盘列表</router-link>
    </PageHeader>

    <p v-if="message" class="form-success" role="status">{{ message }}</p>
    <p v-if="error" class="form-error" role="alert">{{ error }}</p>

    <div v-if="!cards.length" class="empty-state">
      该大盘还没有卡片。点击右上角「+ 添加卡片」绑定服务与指标公式。
    </div>

    <div v-else class="dashboard-card-grid">
      <article v-for="card in cards" :key="card.id" class="dashboard-card">
        <header class="dashboard-card-head">
          <div class="dashboard-card-origin">
            <span class="dashboard-origin-tag">大盘 · {{ board?.name ?? `#${dashboardId}` }}</span>
            <span class="mono small muted">{{ card.service }} · {{ card.targetType }}</span>
          </div>
          <h3 class="dashboard-card-title">{{ card.targetName }}</h3>
          <div class="dashboard-card-meta">
            <span class="status mono">{{ card.formula }}</span>
            <span class="status mono">{{ card.targetKind === "HEARTBEAT" ? "Host" : card.targetKind }}</span>
            <span v-if="card.unit" class="status mono">{{ card.unit }}</span>
            <span
              v-for="(line, idx) in card.thresholdLines"
              :key="idx"
              class="status warn mono"
            >{{ line.direction }} {{ line.value }}</span>
          </div>
        </header>

        <div class="dashboard-card-body">
          <ReportChart
            :series="[{ name: card.formula, points: cardSeriesMap[card.id] ?? [] }]"
            :threshold-lines="card.thresholdLines"
          />
        </div>

        <footer class="dashboard-card-foot">
          <button class="btn btn-ghost btn-sm" type="button" @click="startEdit(card)">编辑</button>
          <button class="btn btn-ghost btn-sm" type="button" @click="toAlert(card)">创建告警</button>
          <button class="btn btn-ghost btn-sm" type="button" @click="deleteTarget = card">删除</button>
        </footer>
      </article>
    </div>

    <SlideDrawer
      :open="drawerOpen"
      :title="editingCardId === null ? '添加大盘卡片' : `编辑卡片 #${editingCardId}`"
      :subtitle="`大盘 · ${board?.name ?? `#${dashboardId}`}`"
      @close="closeDrawer"
    >
      <div class="form-grid-2">
        <div class="form-field">
          <label class="field-label" for="service">服务</label>
          <select id="service" v-model="draft.service" class="select-field">
            <option v-for="s in serviceOptions" :key="s" :value="s">{{ s }}</option>
          </select>
        </div>

        <div class="form-field">
          <label class="field-label" for="target-kind">报表类型</label>
          <select id="target-kind" v-model="draft.targetKind" class="select-field">
            <option value="TRANSACTION">TRANSACTION</option>
            <option value="EVENT">EVENT</option>
            <option value="PROBLEM">PROBLEM</option>
            <option value="METRIC">METRIC</option>
            <option value="HEARTBEAT">Host</option>
          </select>
        </div>

        <div class="form-field">
          <label class="field-label" for="type">指标分类（Type）</label>
          <input id="type" v-model="draft.targetType" class="field mono" placeholder="例如 URL / SQL / CALL / CACHE" />
        </div>

        <div class="form-field">
          <label class="field-label" for="target-name">名称（Name）</label>
          <input id="target-name" v-model="draft.targetName" class="field mono" placeholder="例如 POST /orders" />
        </div>

        <div v-if="draft.targetKind === 'METRIC'" class="form-field is-full">
          <label class="field-label" for="metric-labels">Metric 标签筛选（可选 JSON）</label>
          <input id="metric-labels" v-model="draft.metricLabels" class="field mono" placeholder='例如 {"channel":["app"]}' />
        </div>

        <div class="form-field is-full">
          <label class="field-label" for="formula">公式</label>
          <input id="formula" v-model="draft.formula" class="field mono" placeholder="例如 failures / hits" />
        </div>

        <div class="form-field is-full">
          <label class="field-label" for="time-range">默认时间范围</label>
          <select id="time-range" v-model="draft.timeRange" class="select-field">
            <option value="RECENT_1H">最近 1 小时</option>
            <option value="RECENT_3H">最近 3 小时</option>
            <option value="RECENT_6H">最近 6 小时</option>
            <option value="RECENT_12H">最近 12 小时</option>
            <option value="RECENT_24H">最近 24 小时</option>
            <option value="TODAY">今天</option>
            <option value="THIS_WEEK">本周</option>
          </select>
        </div>

        <div class="form-field is-full">
          <label class="field-label" for="threshold">阈值线（纯视觉对照，留空表示不设）</label>
          <div class="threshold-row">
            <select id="threshold" v-model="draft.thresholdDirection" class="select-field">
              <option value="ABOVE">高于</option>
              <option value="BELOW">低于</option>
            </select>
            <input v-model="draft.thresholdValue" class="field num" type="number" step="0.01" placeholder="留空表示无阈值线" />
          </div>
        </div>
      </div>

      <p class="hint">公式变更会让关联的组织告警跟随新公式，并自动关闭、清零窗口。</p>
      <p v-if="drawerError" class="form-error" role="alert">{{ drawerError }}</p>

      <template #footer>
        <button class="btn btn-ghost" type="button" @click="closeDrawer">取消</button>
        <button class="btn btn-primary" type="button" @click="save">
          {{ editingCardId === null ? "保存卡片" : "更新卡片" }}
        </button>
      </template>
    </SlideDrawer>

    <ConfirmDialog
      :open="Boolean(deleteTarget)"
      title="删除卡片"
      :message="`确定删除卡片「${deleteTarget?.targetName ?? ''}」吗？`"
      confirm-text="确认删除"
      danger
      @confirm="confirmRemove"
      @cancel="deleteTarget = null"
    />
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api, ApiError } from "../api";
import type { CardSeries, Point } from "../api/types";
import type { Card, Dashboard } from "../mock/model";
import ReportChart from "../components/ReportChart.vue";
import PageHeader from "../components/PageHeader.vue";
import TimeScope from "../components/TimeScope.vue";
import SlideDrawer from "../components/SlideDrawer.vue";
import ConfirmDialog from "../components/ConfirmDialog.vue";
import { useTimeScope } from "../composables/useTimeScope";
import { useToast } from "../composables/useToast";

const route = useRoute();
const router = useRouter();
const scope = useTimeScope();
const toast = useToast();
const dashboardId = computed(() => Number(route.params.id));

const range = scope.range;
const bucketSeconds = scope.bucketSeconds;
const board = ref<Dashboard | null>(null);
const cards = ref<Card[]>([]);
const services = ref<{ name: string; instances: string[] }[]>([]);
const cardSeriesMap = ref<Record<number, Point[]>>({});
const drawerOpen = ref(false);
const editingCardId = ref<number | null>(null);
const deleteTarget = ref<Card | null>(null);
const message = ref("");
const error = ref("");
const drawerError = ref("");

const draft = ref({
  service: "",
  targetKind: "TRANSACTION",
  targetType: "URL",
  targetName: "POST /orders",
  metricLabels: "",
  formula: "failures / hits",
  timeRange: "RECENT_24H",
  thresholdDirection: "ABOVE" as "ABOVE" | "BELOW",
  thresholdValue: "0.05",
});

const serviceOptions = computed(() => {
  const names = services.value.map((s) => s.name);
  if (draft.value.service && !names.includes(draft.value.service)) {
    return [draft.value.service, ...names];
  }
  return names;
});

function resetDraft() {
  draft.value = {
    service: services.value[0]?.name ?? "",
    targetKind: "TRANSACTION",
    targetType: "URL",
    targetName: "",
    metricLabels: "",
    formula: "hits",
    timeRange: "RECENT_24H",
    thresholdDirection: "ABOVE",
    thresholdValue: "",
  };
}

function openCreateDrawer() {
  editingCardId.value = null;
  drawerError.value = "";
  resetDraft();
  drawerOpen.value = true;
}

function startEdit(card: Card) {
  editingCardId.value = card.id;
  drawerError.value = "";
  const firstThreshold = card.thresholdLines?.[0];
  draft.value = {
    service: card.service,
    targetKind: card.targetKind,
    targetType: card.targetType,
    targetName: card.targetName,
    metricLabels: card.metricLabels ?? "",
    formula: card.formula,
    timeRange: card.timeRange || "RECENT_24H",
    thresholdDirection: firstThreshold?.direction ?? "ABOVE",
    thresholdValue: firstThreshold ? String(firstThreshold.value) : "",
  };
  drawerOpen.value = true;
}

function closeDrawer() {
  drawerOpen.value = false;
  editingCardId.value = null;
  drawerError.value = "";
}

async function loadAllSeries() {
  const entries = await Promise.all(
    cards.value.map(async (card) => {
      try {
        const res = await api<CardSeries>(`/cards/${card.id}/series`, {
          query: { range: range.value },
        });
        return [card.id, res.points ?? []] as const;
      } catch {
        return [card.id, [] as Point[]] as const;
      }
    }),
  );
  cardSeriesMap.value = Object.fromEntries(entries);
}

function onRange(payload: { range: string; bucketSeconds: number }) {
  scope.setScope(payload);
  void loadAllSeries();
}

async function load() {
  const [boards, loadedCards, loadedServices] = await Promise.all([
    api<Dashboard[]>("/dashboards"),
    api<Card[]>("/cards", { query: { dashboardId: dashboardId.value } }),
    api<{ name: string; instances: string[] }[]>("/services"),
  ]);
  board.value = boards.find((b) => b.id === dashboardId.value) ?? null;
  cards.value = loadedCards;
  services.value = loadedServices;
  if (!draft.value.service && services.value.length) {
    draft.value.service = services.value[0].name;
  }
  await loadAllSeries();
}

async function save() {
  drawerError.value = "";
  message.value = "";
  const rawThreshold = String(draft.value.thresholdValue ?? "").trim();
  const parsedThreshold = rawThreshold === "" ? null : Number(rawThreshold);
  if (rawThreshold !== "" && Number.isNaN(parsedThreshold)) {
    drawerError.value = "阈值线必须为有效数字";
    return;
  }
  const thresholdLines = parsedThreshold === null
    ? []
    : [{ direction: draft.value.thresholdDirection, value: parsedThreshold }];
  const body = {
    service: draft.value.service,
    targetKind: draft.value.targetKind,
    targetType: draft.value.targetType.trim(),
    targetName: draft.value.targetName.trim(),
    metricLabels: draft.value.targetKind === "METRIC" && draft.value.metricLabels.trim()
      ? draft.value.metricLabels.trim()
      : null,
    formula: draft.value.formula.trim(),
    timeRange: draft.value.timeRange,
    thresholdLines,
  };
  try {
    if (editingCardId.value === null) {
      await api(`/dashboards/${dashboardId.value}/cards`, { method: "POST", body });
      toast.success("卡片已创建");
    } else {
      await api(`/cards/${editingCardId.value}`, { method: "POST", body });
      toast.success("卡片已更新（若公式变化，关联告警已自动关闭）");
    }
    closeDrawer();
    cards.value = await api<Card[]>("/cards", { query: { dashboardId: dashboardId.value } });
    await loadAllSeries();
  } catch (e) {
    drawerError.value = e instanceof ApiError ? e.message : "保存失败";
  }
}

async function confirmRemove() {
  if (!deleteTarget.value) return;
  const targetId = deleteTarget.value.id;
  deleteTarget.value = null;
  try {
    await api(`/cards/${targetId}`, { method: "DELETE" });
    cards.value = cards.value.filter((c) => c.id !== targetId);
    toast.success("卡片已删除");
  } catch (e) {
    error.value = e instanceof ApiError ? e.message : "删除失败";
  }
}

async function toAlert(card: Card) {
  await router.push({
    path: "/alerts/new",
    query: {
      cardId: String(card.id),
      orgId: String(board.value?.orgId ?? ""),
    },
  });
}

onMounted(load);
</script>
