<template>
  <nav
    class="pagination-bar"
    :class="{ 'is-compact': compact }"
    :aria-label="ariaLabel"
  >
    <span class="pagination-summary">
      <template v-if="total === 0">共 0 {{ unit }}</template>
      <template v-else-if="compact">{{ startItem }}–{{ endItem }} / {{ total }}</template>
      <template v-else>共 {{ total }} {{ unit }} · 当前第 {{ startItem }}–{{ endItem }} {{ unit }}</template>
    </span>

    <div class="pagination-controls">
      <select
        v-if="!compact && pageSizes.length"
        class="select-field pagination-size"
        :value="pageSize"
        aria-label="每页条数"
        @change="onPageSizeChange"
      >
        <option v-for="size in pageSizes" :key="size" :value="size">每页 {{ size }} 条</option>
      </select>

      <div class="pagination-pages">
        <button
          v-if="!compact"
          class="pagination-btn"
          type="button"
          :disabled="page <= 1"
          aria-label="第一页"
          @click="go(1)"
        >«</button>
        <button
          class="pagination-btn"
          type="button"
          :disabled="page <= 1"
          aria-label="上一页"
          @click="go(page - 1)"
        >‹</button>

        <template v-for="token in pageTokens" :key="String(token)">
          <span v-if="token === '...'" class="pagination-ellipsis">…</span>
          <button
            v-else
            class="pagination-btn"
            :class="{ 'is-active': token === page }"
            type="button"
            :aria-current="token === page ? 'page' : undefined"
            @click="go(token)"
          >{{ token }}</button>
        </template>

        <button
          class="pagination-btn"
          type="button"
          :disabled="page >= totalPages"
          aria-label="下一页"
          @click="go(page + 1)"
        >›</button>
        <button
          v-if="!compact"
          class="pagination-btn"
          type="button"
          :disabled="page >= totalPages"
          aria-label="最后一页"
          @click="go(totalPages)"
        >»</button>
      </div>

      <form v-if="!compact" class="pagination-jump" @submit.prevent="onJump">
        <span>跳至</span>
        <input
          v-model="jumpDraft"
          class="pagination-jump-input"
          type="text"
          inputmode="numeric"
          aria-label="跳转页码"
        />
        <span>页</span>
      </form>
    </div>
  </nav>
</template>

<script setup lang="ts">
import { computed, ref, watch } from "vue";

const props = withDefaults(defineProps<{
  total: number;
  page: number;
  pageSize: number;
  pageSizes?: number[];
  unit?: string;
  compact?: boolean;
  ariaLabel?: string;
}>(), {
  pageSizes: () => [10, 20, 50],
  unit: "条",
  compact: false,
  ariaLabel: "分页导航",
});

const emit = defineEmits<{
  "update:page": [number];
  "update:pageSize": [number];
}>();

const jumpDraft = ref(String(props.page));

const totalPages = computed(() => Math.max(1, Math.ceil(props.total / Math.max(1, props.pageSize))));
const startItem = computed(() => (props.total === 0 ? 0 : (props.page - 1) * props.pageSize + 1));
const endItem = computed(() => Math.min(props.total, props.page * props.pageSize));

watch(() => props.page, (value) => {
  jumpDraft.value = String(value);
});

const pageTokens = computed<(number | "...")[]>(() => {
  const last = totalPages.value;
  if (props.compact) {
    return last <= 3
      ? Array.from({ length: last }, (_, idx) => idx + 1)
      : [1, "...", last];
  }
  if (last <= 7) return Array.from({ length: last }, (_, idx) => idx + 1);
  const current = Math.min(Math.max(1, props.page), last);
  const result: (number | "...")[] = [1];
  if (current > 3) result.push("...");
  const start = Math.max(2, current - 1);
  const end = Math.min(last - 1, current + 1);
  for (let i = start; i <= end; i += 1) result.push(i);
  if (current < last - 2) result.push("...");
  result.push(last);
  return result;
});

function go(target: number) {
  const clamped = Math.min(Math.max(1, Math.trunc(target)), totalPages.value);
  if (clamped !== props.page) emit("update:page", clamped);
}

function onPageSizeChange(event: Event) {
  const next = Number((event.target as HTMLSelectElement).value);
  if (!Number.isFinite(next) || next <= 0) return;
  emit("update:pageSize", next);
  emit("update:page", 1);
}

function onJump() {
  const parsed = Number.parseInt(jumpDraft.value, 10);
  if (Number.isFinite(parsed)) go(parsed);
  else jumpDraft.value = String(props.page);
}
</script>
