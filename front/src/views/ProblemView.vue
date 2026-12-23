<template>
  <section class="workspace-panel problem-panel">
    <PageHeader title="Problem" :breadcrumb="`${service} / Problem`">
      <TimeScope :initial-range="range" :bucket-seconds="600" @change="onRange" />
    </PageHeader>

    <div class="table-toolbar">
      <div class="table-toolbar-group">
        <input
          v-model="search"
          class="field"
          type="search"
          placeholder="筛选异常类名或慢调用 Name..."
          aria-label="筛选问题"
        />
        <div class="preset-group" role="group" aria-label="分类显示">
          <button
            class="preset-btn"
            :class="{ 'is-active': !onlyNonEmpty }"
            type="button"
            @click="onlyNonEmpty = false"
          >全部分类 ({{ presentGroups.length }})</button>
          <button
            class="preset-btn"
            :class="{ 'is-active': onlyNonEmpty }"
            type="button"
            @click="onlyNonEmpty = true"
          >仅有数据 ({{ nonEmptyCount }})</button>
        </div>

        <div class="slow-threshold-bar" role="group" aria-label="慢耗时筛选">
          <span class="field-label" style="margin: 0">慢耗时 &gt;</span>
          <div class="slow-threshold-input-wrap">
            <input
              v-model="minSlowMsDraft"
              class="slow-threshold-input"
              type="number"
              min="0"
              step="50"
              placeholder="全部"
              aria-label="慢耗时阈值毫秒"
              @change="applyDraftThreshold"
            />
            <span class="slow-threshold-unit">ms</span>
          </div>
          <div class="preset-group">
            <button
              v-for="preset in SLOW_PRESETS"
              :key="String(preset.value)"
              class="preset-btn"
              :class="{ 'is-active': minSlowMs === preset.value }"
              type="button"
              @click="setSlowPreset(preset.value)"
            >{{ preset.label }}</button>
          </div>
        </div>
      </div>

      <span class="muted small mono">Samples: [l] 最新 · [o] 中段 · [g] 较早</span>
    </div>

    <div class="problem-matrix">
      <div v-for="group in visibleGroups" :key="group.category" class="problem-group">
        <div
          class="problem-group-title"
          :class="{
            'is-exception': group.total > 0 && group.rawCategory.toUpperCase() === 'EXCEPTION',
            'is-slow': group.total > 0 && group.rawCategory.toUpperCase() !== 'EXCEPTION',
          }"
        >
          <span class="problem-category">{{ group.category }}</span>
          <span class="problem-meta">
            <span class="num" :class="group.total === 0 ? 'num-zero' : ''">{{ group.total }}</span>
            <span>hits</span>
          </span>
        </div>

        <div class="problem-group-body">
          <table class="data-table problem-table">
            <colgroup>
              <col class="col-name" />
              <col class="col-total" />
              <col class="col-p99" />
              <col class="col-samples" />
            </colgroup>
            <thead>
              <tr>
                <th>Name</th>
                <th class="num">Total</th>
                <th class="num">P99</th>
                <th>Samples</th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="row in group.rows"
                :key="row.name"
                class="clickable-row"
                role="link"
                tabindex="0"
                :aria-label="`查看 ${row.name} 趋势`"
                @click="openSeries(group.rawCategory, row.name)"
                @keydown.enter="openSeries(group.rawCategory, row.name)"
              >
                <td class="mono strong">{{ row.name }}</td>
                <td class="num" :class="group.rawCategory.toUpperCase() === 'EXCEPTION' && row.total > 0 ? 'num-danger' : ''">{{ row.total }}</td>
                <td class="num" :class="!group.supportsPercentile || row.tp99 === null ? 'num-zero' : ''">
                  {{ group.supportsPercentile ? row.tp99 ?? "—" : "—" }}
                </td>
                <td class="problem-samples">
                  <div v-if="row.samples.length" class="problem-log">
                    <button
                      v-for="(sample, index) in row.samples"
                      :key="sample.messageId"
                      class="log-glyph"
                      :class="`band-${glyphAt(index, row.samples.length)}`"
                      type="button"
                      :title="tooltip(sample)"
                      @click.stop="openMessageTree(sample.messageId)"
                    >
                      {{ glyphAt(index, row.samples.length) }}
                    </button>
                  </div>
                  <span v-else class="muted small">—</span>
                </td>
              </tr>
              <tr v-if="!group.rows.length">
                <td colspan="4" class="problem-empty">当前筛选条件下没有数据</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { problemLabel, problemOrder } from "../api/problem";
import { api } from "../api";
import TimeScope from "../components/TimeScope.vue";
import PageHeader from "../components/PageHeader.vue";
import { useTimeScope } from "../composables/useTimeScope";

interface Sample {
  messageId: string;
  timestamp: number;
  durationMs: number;
  status: string;
  summary: string;
  traceAvailable: boolean;
}

interface Row {
  name: string;
  total: number;
  tp99: number | null;
  samples: Sample[];
  sampleCount: number;
}

interface Group {
  category: string;
  rawCategory: string;
  total: number;
  supportsPercentile: boolean;
  rows: Row[];
}

const route = useRoute();
const router = useRouter();
const scope = useTimeScope();
const service = computed(() => route.params.service as string);

const groups = ref<Group[]>([]);
const range = scope.range;
const search = ref("");
const onlyNonEmpty = ref(false);
const minSlowMs = ref<number | null>(null);
const minSlowMsDraft = ref("");

const SLOW_PRESETS: { label: string; value: number | null }[] = [
  { label: "全部", value: null },
  { label: ">100ms", value: 100 },
  { label: ">500ms", value: 500 },
  { label: ">1000ms", value: 1000 },
];

const GLYPHS = ["l", "o", "g"] as const;

const presentGroups = computed(() =>
  [...groups.value]
    .filter((group) => group.total > 0)
    .sort((a, b) => problemOrder(a.category) - problemOrder(b.category)),
);

const filteredGroups = computed(() => {
  const kw = search.value.trim().toLowerCase();
  const threshold = minSlowMs.value;
  return presentGroups.value.map((group) => {
    const isSlowGroup = group.supportsPercentile;
    const rows = group.rows.filter((row) => {
      if (kw && !row.name.toLowerCase().includes(kw)) return false;
      if (threshold !== null && isSlowGroup) {
        const p99Ok = row.tp99 !== null && row.tp99 > threshold;
        const sampleOk = row.samples.some((s) => s.durationMs > threshold);
        if (!p99Ok && !sampleOk) return false;
      }
      return true;
    });
    return { ...group, rows };
  });
});

const nonEmptyCount = computed(() => filteredGroups.value.filter((g) => g.rows.length > 0).length);
const visibleGroups = computed(() =>
  onlyNonEmpty.value ? filteredGroups.value.filter((g) => g.rows.length > 0) : filteredGroups.value,
);

function setSlowPreset(value: number | null) {
  minSlowMs.value = value;
  minSlowMsDraft.value = value === null ? "" : String(value);
}

function applyDraftThreshold() {
  const raw = minSlowMsDraft.value.trim();
  if (!raw) {
    minSlowMs.value = null;
    return;
  }
  const parsed = Number(raw);
  minSlowMs.value = Number.isFinite(parsed) && parsed > 0 ? parsed : null;
}

function glyphAt(index: number, total: number): string {
  if (total <= 0) return GLYPHS[0];
  const band = Math.min(GLYPHS.length - 1, Math.floor((index * GLYPHS.length) / total));
  return GLYPHS[band];
}

function tooltip(sample: Sample): string {
  const time = new Date(sample.timestamp).toLocaleString("zh-CN", { hour12: false });
  const state = sample.status === "0" ? "成功" : "失败";
  return `${time} · ${sample.durationMs} ms · ${state}`;
}

function onRange(payload: { range: string; bucketSeconds: number }) {
  scope.setScope(payload);
  void load();
}

async function openMessageTree(messageId: string) {
  await router.push(`/message-trees/${encodeURIComponent(messageId)}`);
}

async function openSeries(category: string, name: string) {
  await router.push(
    `/svc/${service.value}/problem/${encodeURIComponent(category)}/${encodeURIComponent(name)}`
  );
}

async function load() {
  const categories = await api<
    { category: string; total: number; supportsPercentile: boolean }[]
  >("/reports/problem/categories", {
    query: { service: service.value, range: range.value },
  });

  groups.value = await Promise.all(
    categories.map(async (c) => {
      const names = await api<{ name: string; total: number; tp99: number | null }[]>(
        "/reports/problem/names",
        { query: { service: service.value, category: c.category, range: range.value } }
      );

      const rows = await Promise.all(
        names.map(async (n) => {
          const fetched = await api<Sample[]>("/reports/samples", {
            query: {
              kind: "PROBLEM",
              service: service.value,
              type: c.category,
              name: n.name,
              range: range.value,
            },
          });
          return {
            name: n.name,
            total: n.total,
            tp99: n.tp99,
            sampleCount: fetched.length,
            samples: fetched.filter((s) => s.traceAvailable),
          };
        })
      );

      return {
        category: problemLabel(c.category),
        rawCategory: c.category,
        total: c.total,
        supportsPercentile: c.supportsPercentile,
        rows,
      };
    })
  );
}

onMounted(load);
watch(service, load);
</script>
