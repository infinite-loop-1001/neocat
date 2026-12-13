<template>
  <section class="workspace-panel">
    <header class="panel-head">
      <h2>{{ board?.name ?? "大盘" }}</h2>
      <router-link class="btn btn-ghost" to="/dashboards">← 返回大盘列表</router-link>
    </header>

    <p class="hint">
      一张卡片只绑定<strong>一个服务 + 一个指标对象</strong>；同一指标可引用多个统计项并做四则运算。
      界面不列单位，但系统内部校验单位兼容，非法公式不能保存。
    </p>

    <div class="card-editor">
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
            <option value="HEARTBEAT">HEARTBEAT</option>
          </select>
        </div>

        <div class="form-field">
          <label class="field-label" for="type">指标分类（Type）</label>
          <input id="type" v-model="draft.targetType" class="field mono" placeholder="例如 URL / SQL / CALL / CACHE" />
        </div>

        <div class="form-field">
          <label class="field-label" for="target-name">名称（Name）</label>
          <input id="target-name" v-model="draft.targetName" class="field mono" placeholder="Name，例如 POST /orders" />
        </div>

        <div v-if="draft.targetKind === 'METRIC'" class="form-field is-full">
          <label class="field-label" for="metric-labels">Metric 标签筛选（可选 JSON）</label>
          <input id="metric-labels" v-model="draft.metricLabels" class="field mono" placeholder='例如 {"channel":["app"]}' />
        </div>

        <div class="form-field">
          <label class="field-label" for="formula">公式</label>
          <input id="formula" v-model="draft.formula" class="field mono" placeholder="例如 failures / hits" />
        </div>

        <div class="form-field">
          <label class="field-label" for="time-range">时间范围</label>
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

      <div class="alert-actions">
        <button class="btn btn-primary" type="button" @click="save">
          {{ editingCardId === null ? "保存卡片" : `更新卡片 #${editingCardId}` }}
        </button>
        <button v-if="editingCardId !== null" class="btn btn-ghost" type="button" @click="cancelEdit">取消编辑</button>
      </div>
      <p v-if="message" class="form-success" role="status">{{ message }}</p>
      <p v-if="error" class="form-error" role="alert">{{ error }}</p>
    </div>

    <table class="data-table">
      <thead>
        <tr>
          <th>服务 / 指标对象</th>
          <th>公式</th>
          <th>单位</th>
          <th>阈值线</th>
          <th></th>
        </tr>
      </thead>
      <tbody>
        <tr
          v-for="card in cards"
          :key="card.id"
          class="clickable-row"
          :class="{ 'is-focused': card.id === selectedCardId }"
          role="link"
          tabindex="0"
          :aria-label="`查看卡片 ${card.targetType} ${card.targetName}`"
          @click="select(card)"
          @keydown.enter="select(card)"
        >
          <td class="strong">
            <span class="mono muted">{{ card.service }}</span> · {{ card.targetKind }} · {{ card.targetType }} · {{ card.targetName }}
          </td>
          <td class="mono">{{ card.formula }}</td>
          <td class="mono muted">{{ card.unit }}</td>
          <td class="mono muted">
            {{ card.thresholdLines.length ? `${card.thresholdLines[0].direction} ${card.thresholdLines[0].value}` : "—" }}
          </td>
          <td class="actions">
            <button class="btn btn-ghost btn-sm" type="button" @click.stop="startEdit(card)">编辑</button>
            <button class="btn btn-ghost btn-sm" type="button" @click.stop="toAlert(card)">一键创建组织告警</button>
            <button class="btn btn-ghost btn-sm" type="button" @click.stop="remove(card.id)">删除</button>
          </td>
        </tr>
        <tr v-if="!cards.length">
          <td colspan="5" class="empty">该大盘还没有卡片</td>
        </tr>
      </tbody>
    </table>

    <ReportChart v-if="selectedCardId" :series="chartSeries" :threshold-lines="selectedThresholds" :caption="chartCaption" />

    <p class="hint">公式变更会让关联的组织告警跟随新公式，并保存为关闭、窗口清零。</p>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { api, ApiError } from "../api";
import type { CardSeries, Point } from "../api/types";
import type { Card, Dashboard } from "../mock/model";
import ReportChart from "../components/ReportChart.vue";

const route = useRoute();
const router = useRouter();
const dashboardId = computed(() => Number(route.params.id));

const board = ref<Dashboard | null>(null);
const cards = ref<Card[]>([]);
const services = ref<{ name: string; instances: string[] }[]>([]);
const points = ref<Point[]>([]);
const selectedCardId = ref<number | null>(null);
const editingCardId = ref<number | null>(null);
const message = ref("");
const error = ref("");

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

const chartSeries = computed(() => [
  { name: cards.value.find((c) => c.id === selectedCardId.value)?.formula ?? "卡片", points: points.value },
]);
const selectedThresholds = computed(() => cards.value.find((c) => c.id === selectedCardId.value)?.thresholdLines ?? []);
const chartCaption = computed(() => "缺口表示任一输入缺数；除零显示为不可计算，二者语义不同");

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

function startEdit(card: Card) {
  editingCardId.value = card.id;
  message.value = "";
  error.value = "";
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
}

function cancelEdit() {
  editingCardId.value = null;
  error.value = "";
  message.value = "";
  resetDraft();
}

async function load() {
  const boards = await api<Dashboard[]>("/dashboards");
  board.value = boards.find((b) => b.id === dashboardId.value) ?? null;
  cards.value = await api<Card[]>("/cards", { query: { dashboardId: dashboardId.value } });
  services.value = await api<{ name: string; instances: string[] }[]>("/services");
  if (!draft.value.service && services.value.length) {
    draft.value.service = services.value[0].name;
  }
}

async function save() {
  error.value = "";
  message.value = "";
  const rawThreshold = String(draft.value.thresholdValue ?? "").trim();
  const parsedThreshold = rawThreshold === "" ? null : Number(rawThreshold);
  if (rawThreshold !== "" && Number.isNaN(parsedThreshold)) {
    error.value = "阈值线必须为有效数字";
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
      message.value = "卡片已创建。";
    } else {
      const updatedId = editingCardId.value;
      await api(`/cards/${updatedId}`, { method: "POST", body });
      editingCardId.value = null;
      message.value = "卡片已更新；若公式或目标变化，关联组织告警已自动关闭。";
      await reloadCards();
      const updated = cards.value.find((c) => c.id === updatedId);
      if (updated && selectedCardId.value === updatedId) {
        await select(updated);
      }
      return;
    }
    await reloadCards();
  } catch (e) {
    // 单位不兼容等错误在此展示（后端校验）
    error.value = e instanceof ApiError ? e.message : "保存失败";
  }
}

async function reloadCards() {
  cards.value = await api<Card[]>("/cards", { query: { dashboardId: dashboardId.value } });
}

async function select(card: Card) {
  selectedCardId.value = card.id;
  const response = await api<CardSeries>(`/cards/${card.id}/series`, {
    query: { range: card.timeRange },
  });
  points.value = response.points ?? [];
}

async function remove(cardId: number) {
  await api(`/cards/${cardId}`, { method: "DELETE" });
  cards.value = cards.value.filter((c) => c.id !== cardId);
  if (selectedCardId.value === cardId) selectedCardId.value = null;
  if (editingCardId.value === cardId) cancelEdit();
}

async function toAlert(card: Card) {
  await router.push({
    path: "/alerts",
    query: {
      cardId: String(card.id),
      orgId: String(board.value?.orgId ?? ""),
    },
  });
}

onMounted(load);
</script>
